// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.Manifest
import android.app.AlarmManager
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import run.nuri.getagrip.FakeClock
import run.nuri.getagrip.GetAGripApplication
import run.nuri.getagrip.MainActivity
import run.nuri.getagrip.data.MaxRecordEntity
import run.nuri.getagrip.data.SessionTemplateEntity
import run.nuri.getagrip.data.WorkoutLogEntity
import run.nuri.getagrip.engine.DayStamp
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.MaxSource
import run.nuri.getagrip.engine.ReminderTime
import run.nuri.getagrip.engine.RepSummary
import run.nuri.getagrip.engine.RoutineDraft
import run.nuri.getagrip.engine.RoutineShare
import run.nuri.getagrip.engine.RunnerEvent
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.runner.RunnerSession
import run.nuri.getagrip.runner.WorkoutViewModel
import run.nuri.getagrip.store.ProfileID
import run.nuri.getagrip.store.ProfileWorld
import run.nuri.getagrip.store.ReminderAlarms
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The real app with a second person in it: the Activity, the root and the alarms, with
 * nothing yet on screen to switch by. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h820dp-notnight-mdpi", application = GetAGripApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProfileSwitchTests {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var application: GetAGripApplication
    private lateinit var controller: ActivityController<MainActivity>
    private lateinit var morning: SessionTemplateEntity
    private val friend = ProfileID(UUID.fromString("11111111-2222-3333-4444-555555555555"))
    private var theirs: ProfileWorld? = null

    private fun routine(name: String) = SessionTemplateEntity.from(
        RoutineDraft.blank(name).copy(
            plan = SessionPlan(name = name, sets = listOf(SetPlan(repsPerSide = 3)), holdSeconds = 4, leadInSeconds = 0),
            reminders = listOf(ReminderTime(8, 0), ReminderTime(20, 0)), remindersEnabled = true), 0)

    @Before fun launchActualApp() {
        application = ApplicationProvider.getApplicationContext()
        shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        morning = routine("Morning")
        runBlocking {
            application.database.routines().upsert(morning)
            application.database.maxes().upsert(MaxRecordEntity.from(
                grip = GripSpec(), kg = 40.0, source = MaxSource.measured, side = Side.both))
        }
        compose.runOnUiThread {
            val intent = Intent(application, MainActivity::class.java).putExtra("mockDevice", true)
            controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup().visible()
        }
        settle { application.templates.routines.isNotEmpty() }
    }

    @After fun closeActualApp() {
        if (::controller.isInitialized) compose.runOnUiThread { controller.pause().stop().destroy() }
        if (::application.isInitialized) {
            application.gaugeScope.cancel()
            application.storeScope.cancel()
            application.database.close()
            theirs?.database?.close()
        }
    }

    /// Room answers through the real main looper, so the waiting has to run that looper too:
    /// Compose's own clock never does.
    private fun settle(condition: () -> Boolean) {
        compose.waitUntil(5_000) { compose.runOnIdle(condition) }
        compose.waitForIdle()
    }

    /// On the app's own scope and waited for from outside, as a tap would do it: blocking the
    /// main thread here would hold up the very reads the switch waits for.
    private fun show(id: ProfileID) {
        compose.runOnIdle { application.storeScope.launch { application.profiles.show(id) } }
        settle { application.profiles.active.id == id }
        if (id == friend) theirs = application.profiles.active
    }

    private fun tab(name: String) = compose.onNode(hasText(name) and hasClickAction())

    @Test fun somebodyNewCopiesOnlyTheRoutinesTheyTick() {
        compose.runOnIdle { application.storeScope.launch { application.templates.create(routine("Evening").draft) } }
        settle { application.templates.routines.size == 2 }
        assertFalse(application.profiles.hasOthers, "you alone have nobody to copy from")
        show(friend)
        settle { compose.onAllNodesWithTag("today.copyFromProfile").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("today.copyFromProfile").performScrollTo().performClick()
        settle { compose.onAllNodesWithTag("copyRoutines.row.1").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("copyRoutines.copy").assertIsNotEnabled()
        compose.onNodeWithTag("copyRoutines.row.1").performClick()
        compose.onNodeWithTag("copyRoutines.row.0").performClick()
        compose.onNodeWithTag("copyRoutines.row.1").performClick().assertIsOff()
        compose.onNodeWithTag("copyRoutines.row.0").assertIsOn()
        compose.onNodeWithTag("copyRoutines.copy").performClick()
        settle { application.profiles.active.templates.routines.isNotEmpty() }
        settle { compose.onAllNodesWithTag("copyRoutines.copy").fetchSemanticsNodes().isEmpty() }
        assertEquals(listOf("Morning"), application.profiles.active.templates.routines.map { it.name })
        compose.onNodeWithText("Morning").assertExists()
        assertFalse(application.profiles.active.templates.routines.single().remindersEnabled)

        // And another one later, from the New routine card.
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
        compose.onNodeWithTag("today.copyFromProfile").performClick()
        settle { compose.onAllNodesWithTag("copyRoutines.row.1").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("copyRoutines.row.1").performClick()
        compose.onNodeWithTag("copyRoutines.copy").performClick()
        settle { application.profiles.active.templates.routines.size == 2 }
        settle { compose.onAllNodesWithTag("copyRoutines.copy").fetchSemanticsNodes().isEmpty() }
        assertEquals(listOf("Morning", "Evening"), application.profiles.active.templates.routines.map { it.name })
        compose.onNodeWithText("Evening").assertIsDisplayed()
        assertEquals(2, application.templates.routines.size, "yours have not moved")
    }

    @Test fun eachPersonHasTheirOwnAppAndTheirOwnPlaceInIt() {
        compose.onNodeWithText("Morning").assertExists()
        tab("Benchmarks").performClick()
        val card = "maxes.card.${GripSpec().key}"
        settle { application.profiles.active.historyFeed.hasLoaded }
        compose.onNodeWithTag(card).assertExists()
        assertFalse(isOpen())
        compose.onNodeWithTag(card).performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(isOpen())

        show(friend)
        tab("Today").assertIsSelected()
        compose.onNodeWithText("Morning").assertDoesNotExist()
        tab("History").performClick()

        show(ProfileID.own)
        tab("Benchmarks").assertIsSelected()
        compose.onNodeWithTag(card).assertExists()
        assertTrue(isOpen(), "the card left open is still open")

        show(friend)
        tab("History").assertIsSelected()
        tab("Benchmarks").performClick()
        compose.onNodeWithTag(card).assertDoesNotExist()
        show(ProfileID.own)
        tab("Today").performClick()
        compose.onNodeWithText("Morning").assertExists()
    }

    private fun isOpen(): Boolean =
        compose.onAllNodesWithTag("maxes.edit.${GripSpec().key}").fetchSemanticsNodes().isNotEmpty()

    /// The finished trend is kept with the history it came from, and that is one person's.
    @Test fun aFriendsTrendNeverShowsYours() {
        fun trained(name: String) = Instant.parse("2026-03-01T08:00:00Z").let { start ->
            WorkoutLogEntity.from(SessionPlan(name = name), null, name, 2,
                listOf(RepSummary(grip = GripSpec(), heldSeconds = 10.0, peakKg = 22.0, avgKg = 20.0)),
                start, start.plusSeconds(600), DayStamp.trainingDayOf(start))
        }
        fun trend(name: String) = compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty()
        runBlocking { application.database.logs().upsert(trained("Your load")) }
        compose.runOnIdle { application.profiles.own.historyFeed.refresh() }
        tab("History").performClick()
        settle { trend("Your load") }

        show(friend)
        runBlocking { theirs!!.database.logs().upsert(trained("Their load")) }
        compose.runOnIdle { theirs!!.historyFeed.refresh() }
        tab("History").performClick()
        settle { trend("Their load") }
        assertFalse(trend("Your load"))

        show(ProfileID.own)
        settle { trend("Your load") }
        assertFalse(trend("Their load"))
    }

    @Test fun rotatingWithAFriendOnScreenKeepsBothPlaces() {
        tab("Settings").performClick()
        show(friend)
        tab("History").performClick()
        compose.runOnUiThread { controller.recreate() }
        compose.waitForIdle()
        assertEquals(friend, application.profiles.active.id)
        tab("History").assertIsSelected()
        show(ProfileID.own)
        tab("Settings").assertIsSelected()
    }

    @Test fun aSharedRoutineGoesToWhoeverIsOnScreen() {
        show(friend)
        val url = assertNotNull(RoutineShare.url(RoutineDraft.blank("Shared").copy(
            plan = SessionPlan(name = "Shared", sets = listOf(SetPlan(repsPerSide = 5))))))
        compose.runOnUiThread {
            controller.newIntent(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        }
        compose.waitForIdle()
        compose.onNodeWithText("Shared routine").assertIsDisplayed()
        compose.runOnIdle { assertNull(application.templates.pendingImport) }
    }

    // MARK: - Yours, whoever is on screen

    private val alarms get() = shadowOf(application.getSystemService(AlarmManager::class.java))

    private fun reminders(): List<String> = alarms.scheduledAlarms.mapNotNull { alarm ->
        shadowOf(assertNotNull(alarm.operation)).savedIntent
            .takeIf { it.action == ReminderAlarms.action }?.getStringExtra(ReminderAlarms.extraTitle)
    }

    @Test fun showingAFriendLeavesYourAlarmsAlone() {
        // Noted with whatever was set before, until all of it is.
        settle { reminders().size == 2 && application.settings.scheduledReminderIdentifiers.size == 2 }
        val ledger = application.settings.scheduledReminderIdentifiers
        show(friend)
        assertEquals(listOf("Morning", "Morning"), reminders())
        assertEquals(ledger, application.settings.scheduledReminderIdentifiers)
    }

    /// A restart takes every alarm with it, and the receiver puts back yours — from your
    /// store, with a friend's routines on screen.
    @Test fun aRestartRebuildsYourRemindersWithAFriendOnScreen() {
        settle { reminders().size == 2 }
        show(friend)
        runBlocking { theirs!!.database.routines().upsert(routine("Evening")) }
        val manager = application.getSystemService(AlarmManager::class.java)
        alarms.scheduledAlarms.toList().forEach { manager.cancel(assertNotNull(it.operation)) }
        assertEquals(emptyList(), reminders())

        compose.runOnUiThread { application.sendBroadcast(Intent(Intent.ACTION_BOOT_COMPLETED)) }
        settle { reminders().size == 2 }
        assertEquals(listOf("Morning", "Morning"), reminders())
    }

    @Test fun onlyYourStoreIsLentThePermissionAsk() {
        show(friend)
        compose.runOnIdle {
            assertNotNull(application.templates.notificationPermissionGate)
            assertNull(application.profiles.active.templates.notificationPermissionGate)
        }
    }

    // MARK: - A workout belongs to whoever started it

    /// Finished after a switch, a workout is still kept in, and cleared from, the file of
    /// the person who started it.
    @Test fun aWorkoutKeepsTheUnsavedSessionFileItStartedWith() {
        val yours = application.profiles.own.sessionDrafts
        val clock = FakeClock()
        lateinit var model: WorkoutViewModel
        compose.runOnIdle {
            model = ViewModelProvider(controller.get())[WorkoutViewModel::class.java]
            assertTrue(model.start(morning, yours) { scope ->
                RunnerSession(plan = morning.plan, routineName = morning.name,
                    device = application.deviceStore(useMock = true), timerOnly = true, scope = scope, clock = clock)
            })
        }
        compose.waitForIdle()
        show(friend)
        compose.runOnIdle {
            val workout = assertNotNull(model.active)
            repeat(60) { clock.uptime += 0.1; workout.session.tickNow() }
            workout.session.send(RunnerEvent.Abort)
        }
        compose.waitForIdle()
        assertEquals("Morning", assertNotNull(yours.load()).templateName)
        assertNull(theirs!!.sessionDrafts.load())

        compose.runOnIdle { model.finish(assertNotNull(model.active)) }
        assertNull(yours.load())
    }
}
