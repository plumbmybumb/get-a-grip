// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.store

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/// Who is told about an update, and how often. A `launch` is a new `SettingsStore` over the
/// same file, which is all a process leaves the next one.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WhatsNewTests {
    private val context = RuntimeEnvironment.getApplication()
    private val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val key = intPreferencesKey("whatsNew.shown")

    // One settings file for the whole test process, so each test starts it empty.
    @Before fun empty() = wipe()
    @After fun tearDown() { finishWrites(); wipe(); owner.cancel() }

    private fun wipe() { runBlocking { context.settingsDataStore.edit { it.clear() } } }
    private fun finishWrites() = runBlocking { owner.coroutineContext[Job]!!.children.toList().joinAll() }
    private fun stored(): Int? {
        finishWrites()
        return runBlocking { context.settingsDataStore.data.first() }[key]
    }

    private fun launch(hadDatabase: () -> Boolean): WhatsNew {
        finishWrites()
        return WhatsNew(SettingsStore(context, owner)).apply { decide(hadDatabase) }
    }

    @Test fun whoIsTold() {
        assertFalse(WhatsNew.isDue(shown = null, hadDatabase = false), "a new install")
        assertTrue(WhatsNew.isDue(shown = null, hadDatabase = true), "an update from before there was a number")
        assertTrue(WhatsNew.isDue(shown = WhatsNew.CURRENT - 1, hadDatabase = true))
        assertFalse(WhatsNew.isDue(shown = WhatsNew.CURRENT, hadDatabase = true))
        assertFalse(WhatsNew.isDue(shown = WhatsNew.CURRENT + 1, hadDatabase = true), "back on an older version")
        // Restored from a backup of a phone that had seen it, before this one has a database.
        assertFalse(WhatsNew.isDue(shown = WhatsNew.CURRENT, hadDatabase = false))
    }

    @Test fun aNewInstallIsNeverTold() {
        assertFalse(launch { false }.isDue)
        assertEquals(WhatsNew.CURRENT, stored(), "noted before the database exists")
        assertFalse(launch { true }.isDue, "nor on the second launch, which finds one")
    }

    /// The database is opened as soon as this returns. A run that ends right after that must
    /// not leave one without the number: the next launch would take it for an update.
    @Test fun aNewInstallIsOnDiskBeforeTheDatabaseIsOpened() {
        val neverRuns = CoroutineScope(SupervisorJob() + object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
        })
        WhatsNew(SettingsStore(context, neverRuns)).decide { false }
        assertEquals(WhatsNew.CURRENT, stored())
        assertFalse(launch { true }.isDue)
    }

    @Test fun anUpdateIsToldOnce() {
        assertTrue(launch { true }.isDue)
        assertEquals(null, stored(), "not seen yet")
        val second = launch { true }
        assertTrue(second.isDue, "a launch that never got to show it has not used it up")
        second.appeared()
        assertFalse(second.isDue)
        assertEquals(WhatsNew.CURRENT, stored(), "seen once it is up, not once it is closed")
        assertFalse(launch { true }.isDue)
    }

    @Test fun theNumberDecidesOnceThereIsOne() {
        for ((shown, isTold) in listOf(WhatsNew.CURRENT - 1 to true, WhatsNew.CURRENT to false, WhatsNew.CURRENT + 1 to false)) {
            runBlocking { context.settingsDataStore.edit { it[key] = shown } }
            val launched = launch { error("the disk is not asked once there is a number") }
            assertEquals(isTold, launched.isDue, "$shown")
            assertEquals(shown, stored())
        }
    }

    /// One number for the device: what a person's own settings hold never includes it.
    @Test fun theNumberIsTheDevicesAndNobodysOwn() {
        launch { true }.appeared()
        finishWrites()
        val names = runBlocking { context.settingsDataStore.data.first() }.asMap().keys.map { it.name }
        assertEquals(listOf("whatsNew.shown"), names)
    }

    @Test fun debugRunsAreLeftAlone() {
        assertTrue(WhatsNew.isDue(true, listOf()))
        for (extra in listOf("seedRoutine", "seedNoRoutines", "previewRunner", "previewLog", "mockDevice")) {
            assertFalse(WhatsNew.isDue(true, listOf(extra)), extra)
            assertTrue(WhatsNew.isDue(false, listOf(extra, "whatsNew")), extra)
        }
        assertFalse(WhatsNew.isDue(false, listOf("other")))
    }
}
