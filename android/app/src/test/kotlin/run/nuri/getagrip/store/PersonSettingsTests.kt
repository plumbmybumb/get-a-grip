// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.store

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import run.nuri.getagrip.engine.GaugeKind
import run.nuri.getagrip.ui.units.WeightUnit
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/// Your settings must be exactly where the last version left them, and nobody else's may
/// land on top of them. Read back from the file itself, under names spelled out here.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PersonSettingsTests {
    private val context = RuntimeEnvironment.getApplication()
    private val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val friendID = "11111111-2222-3333-4444-555555555555"
    private val friend = ProfileID(UUID.fromString(friendID))
    private val routine = UUID.fromString("66666666-7777-8888-9999-000000000000")

    // One settings file for the whole test process, so each test starts it empty.
    @Before fun empty() = wipe()
    @After fun tearDown() { finishWrites(); wipe(); owner.cancel() }

    private fun wipe() { runBlocking { context.settingsDataStore.edit { it.clear() } } }
    private fun finishWrites() = runBlocking { owner.coroutineContext[Job]!!.children.toList().joinAll() }
    private fun stored(): Map<String, Any> {
        finishWrites()
        return runBlocking { context.settingsDataStore.data.first() }.asMap()
            .entries.associate { (key: Preferences.Key<*>, value) -> key.name to value }
    }

    /// The first launch does both at once: reminders are noted while the one blocking write
    /// holds the main thread, which the other must not be waiting for.
    @Test fun aBlockingWriteNeverWaitsForOneAskedForOnTheSameThread() {
        val settings = SettingsStore(context, owner)
        val main = Executors.newSingleThreadExecutor()
        val done = CountDownLatch(1)
        try {
            CoroutineScope(main.asCoroutineDispatcher()).launch {
                launch { settings.setScheduledReminderIdentifiers(setOf("doigt.routine.A.r0480")) }
                launch { settings.setProfileList(ProfileList()) }
                yield()
                settings.setWhatsNewShownNow(1)
            }.invokeOnCompletion { done.countDown() }
            assertTrue(done.await(20, TimeUnit.SECONDS), "the two wait for each other")
        } finally {
            // What it never got to run, or the file stays locked for every test after this one.
            main.shutdownNow().forEach(Runnable::run)
        }
    }

    @Test fun yourValuesKeepTheKeysEveryVersionHasUsed() {
        val settings = SettingsStore(context, owner)
        settings.setLastStartedRoutineID(routine)
        settings.setLastStartedDayRaw(20_500)
        settings.setDraftStash("{}")
        settings.setBodyWeightKg(72.5)
        settings.setWeightUnit(WeightUnit.kg)
        settings.save(GaugeKind.progressor)
        settings.setDidAskNotificationPermission(true)
        settings.setDeniedNotifications(true)
        settings.setTrainingDayRepairVersion(1)
        runBlocking { settings.setScheduledReminderIdentifiers(setOf("doigt.routine.A.r0480")) }
        settings.setReviewRequested(true)
        settings.setFrezIntroSeen(true)
        settings.setCueSoundEnabled(true)
        settings.setCueVolume(1.0)

        assertEquals(
            mapOf(
                "lastStartedRoutineID" to routine.toString(),
                "lastStartedDayRaw" to 20_500,
                "draftStash" to "{}",
                "bodyWeightKg" to 72.5,
                "weightUnit" to "kg",
                "gauge.kind" to GaugeKind.progressor.rawValue,
                "didAskNotificationPermission" to true,
                "deniedNotifications" to true,
                "repair.trainingDays.version" to 1,
                "reminders.scheduled" to "doigt.routine.A.r0480",
                "reviewRequested" to true,
                "frezIntroSeen" to true,
                "cueSoundEnabled" to true,
                "cueVolume" to 1.0,
            ),
            stored(),
        )
        // What a store is given for you IS the settings store, not a second copy of it.
        assertEquals(settings, settings.forProfile(ProfileID.own))
    }

    @Test fun whatAnEarlierVersionWroteIsStillRead() {
        runBlocking {
            context.settingsDataStore.edit {
                it[stringPreferencesKey("lastStartedRoutineID")] = routine.toString()
                it[intPreferencesKey("lastStartedDayRaw")] = 20_500
                it[stringPreferencesKey("draftStash")] = "{}"
                it[doublePreferencesKey("bodyWeightKg")] = 72.5
            }
        }
        val yours = SettingsStore(context, owner).forProfile(ProfileID.own)
        assertEquals(routine, yours.lastStartedRoutineID)
        assertEquals(20_500, yours.lastStartedDayRaw)
        assertEquals("{}", yours.draftStash)
        assertEquals(72.5, yours.bodyWeightKg)
    }

    @Test fun aFriendsValuesCarryTheirIdAndLeaveYoursAlone() {
        val settings = SettingsStore(context, owner)
        settings.setBodyWeightKg(72.5)
        settings.setDraftStash("yours")
        val theirs = settings.forProfile(friend)
        assertNull(theirs.bodyWeightKg, "a new person has never been weighed")
        assertNull(theirs.draftStash)

        theirs.setLastStartedRoutineID(routine)
        theirs.setLastStartedDayRaw(20_501)
        theirs.setDraftStash("theirs")
        theirs.setBodyWeightKg(55.0)

        assertEquals(72.5, settings.bodyWeightKg)
        assertEquals("yours", settings.draftStash)
        assertNull(settings.lastStartedRoutineID)
        assertEquals(
            mapOf(
                "bodyWeightKg" to 72.5,
                "draftStash" to "yours",
                "lastStartedRoutineID.$friendID" to routine.toString(),
                "lastStartedDayRaw.$friendID" to 20_501,
                "draftStash.$friendID" to "theirs",
                "bodyWeightKg.$friendID" to 55.0,
            ),
            stored(),
        )

        val relaunched = SettingsStore(context, owner)
        assertEquals(55.0, relaunched.forProfile(friend).bodyWeightKg)
        assertEquals("theirs", relaunched.forProfile(friend).draftStash)
        assertEquals(72.5, relaunched.bodyWeightKg)

        theirs.setDraftStash(null)
        theirs.setBodyWeightKg(null)
        assertEquals(setOf("bodyWeightKg", "draftStash", "lastStartedRoutineID.$friendID",
            "lastStartedDayRaw.$friendID"), stored().keys)
    }

    /// The note of which alarms are set is what the next plan cancels from. A friend's store
    /// receives settings that do not have it at all.
    @Test fun aFriendsSettingsHoldNoReminderLedger() {
        val settings = SettingsStore(context, owner)
        assertTrue((settings as Any) is ReminderLedger)
        assertFalse((settings.forProfile(friend) as Any) is ReminderLedger)
    }
}
