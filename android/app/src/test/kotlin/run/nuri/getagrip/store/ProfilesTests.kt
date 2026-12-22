// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.store

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import run.nuri.getagrip.data.SessionTemplateEntity
import run.nuri.getagrip.data.WorkoutLogEntity
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.ReminderTime
import run.nuri.getagrip.engine.RepSummary
import run.nuri.getagrip.engine.RoutineDraft
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/// Two people on one phone, over real database files: nothing of one may reach the other,
/// and nothing of anybody else's may reach your reminders.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProfilesTests {
    private val context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val clock = DayClock()
    private val alarms = CountingScheduler()
    private val settings = SettingsStore(context, scope)
    private val profiles = Profiles(context, clock, settings, alarms, scope)
    private val friend = ProfileID(UUID.fromString("11111111-2222-3333-4444-555555555555"))
    private val opened = mutableSetOf<ProfileWorld>()

    private class CountingScheduler : AlarmScheduler {
        var plans = 0
        var applied: List<ReminderPlanner.PlannedReminder> = emptyList()
        override suspend fun apply(planned: List<ReminderPlanner.PlannedReminder>) {
            plans += 1
            applied = planned
        }
    }

    @After fun tearDown() {
        opened += profiles.own
        opened.forEach { it.database.close() }
        scope.cancel()
        context.databaseList().forEach { context.deleteDatabase(it) }
        context.filesDir.listFiles()?.forEach { it.delete() }
    }

    private suspend fun shown(id: ProfileID): ProfileWorld {
        assertTrue(profiles.show(id))
        return profiles.active.also { opened += it }
    }

    private fun reminding(name: String) = RoutineDraft.blank(name).copy(
        plan = SessionPlan(name = name, sets = listOf(SetPlan(targetLoKg = 10.0, targetHiKg = 12.0, repsPerSide = 3))),
        reminders = listOf(ReminderTime(8, 0), ReminderTime(20, 0)),
        remindersEnabled = true,
    )

    private fun session(template: SessionTemplateEntity) = WorkoutLogEntity.from(
        plan = template.plan, templateID = template.id, templateName = template.name,
        sessionsPerDayTarget = 2, reps = listOf(RepSummary(grip = GripSpec())),
        startedAt = Instant.now(), finishedAt = Instant.now(), day = clock.today,
    )

    @Test fun yourOwnKeepsTheNamesItHasAlwaysHad() = runBlocking<Unit> {
        assertEquals("getagrip", ProfileID.own.databaseName)
        assertEquals("bodyWeightKg", ProfileID.own.settingsKey("bodyWeightKg"))
        assertEquals("finished-session-draft.json", ProfileID.own.sessionDraftFileName)

        assertNotNull(profiles.own.templates.create(reminding("Morning")))
        assertEquals("getagrip", profiles.own.database.openHelper.databaseName)
        assertTrue(context.getDatabasePath("getagrip").exists())
        assertSame(profiles.own, profiles.active, "with one person, that person is on screen")

        val theirs = shown(friend)
        assertEquals("getagrip-11111111-2222-3333-4444-555555555555", theirs.database.openHelper.databaseName)
        assertEquals("finished-session-draft-11111111-2222-3333-4444-555555555555.json",
            friend.sessionDraftFileName)
    }

    @Test fun interleavedSavesLandWithWhoeverMadeThem() = runBlocking<Unit> {
        val yours = profiles.own
        val theirs = shown(friend)
        repeat(5) { index ->
            launch { assertNotNull(yours.templates.create(reminding("Mine $index"))) }
            launch { assertNotNull(theirs.templates.create(reminding("Theirs $index"))) }
        }
        while (yours.database.routines().all().size < 5 || theirs.database.routines().all().size < 5) delay(5)

        assertEquals(List(5) { "Mine $it" }.toSet(), yours.database.routines().all().map { it.name }.toSet())
        assertEquals(List(5) { "Theirs $it" }.toSet(), theirs.database.routines().all().map { it.name }.toSet())
    }

    @Test fun aFriendsStoreNeverReachesThePlannerNorAsksToNotify() = runBlocking<Unit> {
        assertNotNull(profiles.own.templates.create(reminding("Morning")))
        val planned = alarms.applied
        val plans = alarms.plans
        assertEquals(2, planned.size)

        val theirs = shown(friend).templates
        var asked = 0
        theirs.notificationPermissionGate = NotificationPermissionGate { asked += 1 }
        val made = assertNotNull(theirs.create(reminding("Evening")))
        assertTrue(theirs.update(made, reminding("Evening burn")))
        assertNotNull(theirs.duplicate(made))
        assertTrue(theirs.delete(made))
        theirs.undoDelete()
        theirs.syncDerived()
        clock.advance(clock.today + 1)
        theirs.refreshIfDayChanged()

        assertEquals(plans, alarms.plans, "not one plan, not even an empty one, which would cancel yours")
        assertEquals(planned, alarms.applied)
        assertEquals(0, asked)
        assertFalse(settings.didAskNotificationPermission)
    }

    @Test fun noDoorKeepsAFriendsRoutineWithItsRemindersOn() = runBlocking<Unit> {
        val theirs = shown(friend)
        val store = theirs.templates
        suspend fun assertAllOff(door: String) {
            val rows = theirs.database.routines().all()
            assertTrue(rows.isNotEmpty())
            assertEquals(emptyList(), rows.filter { it.remindersEnabled }.map { it.name }, door)
        }

        val made = assertNotNull(store.create(reminding("Evening")))
        assertFalse(made.remindersEnabled, "the answer is the row that was kept")
        assertAllOff("create")
        assertTrue(store.update(made, reminding("Evening burn")))
        assertAllOff("edit")
        assertNotNull(store.duplicate(assertNotNull(store.routine(made.id))))
        assertAllOff("duplicate")
        assertNotNull(store.importRoutine(reminding("Shared")))
        assertAllOff("import")

        // A row that arrived switched on some other way is put right by the next write to it.
        suspend fun switchedOn() {
            val row = assertNotNull(theirs.database.routines().byId(made.id))
            theirs.database.routines().upsert(row.copy(remindersEnabled = true))
        }
        switchedOn()
        assertTrue(store.delete(made))
        store.undoDelete()
        assertAllOff("undo")
        switchedOn()
        assertTrue(store.scaleKgTargets(GripSpec(), 1.1, listOf(made.id)))
        assertAllOff("rescale")
        switchedOn()
        store.makePrimary(theirs.database.routines().all().maxByOrNull { it.sortIndex }!!)
        assertAllOff("reorder")
        // The times stay: only the switch is not theirs to have.
        assertEquals(2, assertNotNull(store.routine(made.id)).reminders.size)
    }

    @Test fun yourOwnRemindersAreKeptAsSaved() = runBlocking<Unit> {
        val made = assertNotNull(profiles.own.templates.create(reminding("Morning")))
        assertTrue(made.remindersEnabled)
        assertTrue(profiles.own.database.routines().all().single().remindersEnabled)
    }

    @Test fun aNewDayReachesEveryOpenStore() = runBlocking<Unit> {
        val yours = profiles.own
        val mine = assertNotNull(yours.templates.create(reminding("Morning")))
        val theirs = shown(friend)
        val other = assertNotNull(theirs.templates.create(reminding("Evening")))
        yours.database.logs().upsert(session(mine))
        theirs.database.logs().upsert(session(other))
        yours.templates.syncDerived()
        theirs.templates.syncDerived()
        assertEquals(1, yours.templates.completed(mine))
        assertEquals(1, theirs.templates.completed(other))
        val plans = alarms.plans

        clock.advance(clock.today + 1)
        profiles.refreshIfDayChanged()

        assertEquals(0, theirs.templates.completed(other), "the one on screen")
        assertEquals(0, yours.templates.completed(mine), "and yours, behind it")
        assertEquals(plans + 1, alarms.plans, "whose reminders for the new day are planned from it")
        assertTrue(alarms.applied.none { it.suppressToday })
    }

    @Test fun switchingWaitsForWhatTheOutgoingStoreIsWriting() = runBlocking<Unit> {
        val yours = profiles.own
        val row = SessionTemplateEntity.from(reminding("Late"), 0)
        val started = CompletableDeferred<Unit>()
        val disk = CompletableDeferred<Unit>()
        val saving = launch {
            yours.gateway.write { started.complete(Unit); disk.await(); it.putRoutine(row) }
        }
        started.await()
        val switching = async { shown(friend) }
        delay(100)
        assertFalse(switching.isCompleted)
        assertSame(yours, profiles.active, "nobody else is shown while a save is under way")

        disk.complete(Unit)
        switching.await()
        assertEquals(listOf("Late"), yours.database.routines().all().map { it.name })
        assertEquals(friend, profiles.active.id)
        saving.join()
    }

    /// A real save is several turns of the lane. Between two of them it is free for an
    /// instant, which is not the same as finished.
    @Test fun settlingOutlastsASaveOfSeveralTurns() = runBlocking<Unit> {
        val gateway = profiles.own.gateway
        val started = CompletableDeferred<Unit>()
        val disk = CompletableDeferred<Unit>()
        val saving = launch {
            gateway.write { started.complete(Unit); disk.await() }
            gateway.allRoutines()
            gateway.write { it.putRoutine(SessionTemplateEntity.from(reminding("Late"), 0)) }
        }
        started.await()
        val settled = async { gateway.settle(); saving.isCompleted }
        disk.complete(Unit)
        assertTrue(settled.await())
    }

    @Test fun somebodyIsReadBeforeTheyAreShown() = runBlocking<Unit> {
        val theirs = shown(friend)
        val made = assertNotNull(theirs.templates.create(reminding("Evening")))
        shown(ProfileID.own)
        // Written behind the store's back: only a read on the way in can know.
        theirs.database.logs().upsert(session(made))
        assertEquals(0, theirs.templates.completed(made))

        assertSame(theirs, shown(friend), "once open, somebody stays open")
        assertEquals(1, theirs.templates.completed(made))
    }

    @Test fun somebodyWhoCannotBeReadIsNotShown() = runBlocking<Unit> {
        // A folder where the database should be: it can neither open nor be mistaken for new.
        val blocked = context.getDatabasePath(friend.databaseName)
        assertTrue(File(blocked, "kept").mkdirs())

        assertFalse(profiles.show(friend))
        assertSame(profiles.own, profiles.active)
        assertTrue(File(blocked, "kept").exists(), "and nothing of theirs is deleted")
        blocked.deleteRecursively()
    }

    @Test fun theLaunchRepairIsYoursAlone() = runBlocking<Unit> {
        settings.setTrainingDayRepairVersion(0)
        assertEquals(0, shown(friend).templates.repairTrainingDaysOnce())
        assertEquals(0, settings.trainingDayRepairVersion, "a friend's store must not spend the device's one pass")
        profiles.own.templates.repairTrainingDaysOnce()
        assertEquals(TemplateStore.trainingDayRepairVersion, settings.trainingDayRepairVersion)
    }
}
