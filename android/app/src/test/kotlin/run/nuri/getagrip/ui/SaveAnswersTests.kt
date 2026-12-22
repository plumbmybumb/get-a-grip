// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import run.nuri.getagrip.FakeClock
import run.nuri.getagrip.RecordingProgressorClient
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.engine.*
import run.nuri.getagrip.inertScope
import run.nuri.getagrip.store.*
import run.nuri.getagrip.ui.builder.BuilderMode
import run.nuri.getagrip.ui.builder.RoutineBuilderHost
import run.nuri.getagrip.ui.history.SessionLogSheet
import run.nuri.getagrip.ui.theme.GetAGripTheme
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/// A Save with something missing is grey and still answers: it goes to what is missing, once,
/// and saves nothing.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h900dp-mdpi")
class SaveAnswersTests {
    @get:Rule val compose = createComposeRule()

    private val db = GetAGripDatabase.inMemory(RuntimeEnvironment.getApplication())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val settings = SettingsStore(RuntimeEnvironment.getApplication(), settingsScope)
    private val store = TemplateStore(RoomStoreGateway(db), DayClock(), settings, RecordingAlarmScheduler(), scope)
    private val device = DeviceStore(client = RecordingProgressorClient(), scope = inertScope(), clock = FakeClock())
    private val ticks = mutableListOf<HapticFeedbackType>()
    private val haptics = object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { ticks += hapticFeedbackType }
    }
    private var closed = 0

    @After fun close() { scope.cancel(); settingsScope.cancel(); db.close() }

    private fun show(mode: BuilderMode? = null) {
        compose.setContent {
            CompositionLocalProvider(LocalTemplateStore provides store, LocalSettingsStore provides settings,
                LocalDeviceStore provides device, LocalHapticFeedback provides haptics,
                LocalHistoryFeed provides HistoryFeed.of(emptyList(), emptyList(), scope)) {
                GetAGripTheme {
                    if (mode != null) RoutineBuilderHost(mode = mode, onDone = { closed++ })
                    else SessionLogSheet(onClose = { closed++ })
                }
            }
        }
        compose.waitForIdle()
        ticks.clear()
    }

    private fun rejects() = ticks.count { it == HapticFeedbackType.Reject }
    private fun routines() = runBlocking { db.routines().all().size }
    private fun logs() = runBlocking { db.logs().all().size }
    private fun left(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.left

    private fun says(reason: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, reason)

    /// Every place `text` was in over the next half second, frame by frame.
    private fun places(text: String, action: () -> Unit): Set<Float> {
        compose.mainClock.autoAdvance = false
        action()
        val seen = (0 until 40).map {
            compose.mainClock.advanceTimeByFrame()
            left(text)
        }.toSet()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        return seen
    }

    @Test fun saveWithNoSetsGoesToTheSetsAndSavesNothing() {
        show(BuilderMode.AddAnother)
        compose.onNodeWithText("Save").assert(says("Add at least one set with a pull in it.")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Add a set").assertIsDisplayed()
        assertEquals(1, rejects())
        assertEquals(0, routines())
        assertEquals(0, closed)

        compose.onNodeWithText("Add a set").performClick()
        compose.onNodeWithText("Save").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
            .performClick()
        compose.waitUntil(5_000) { closed > 0 }
        assertEquals(1, routines())
        assertEquals(1, rejects())
    }

    @Test fun theLastPagesSaveGoesBackToTheSets() {
        show(BuilderMode.AddAnother)
        compose.onNodeWithText("Next").performClick()
        compose.onNodeWithText("Next").performClick()
        compose.onNodeWithText("Save routine").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Add a set").assertIsDisplayed()
        assertEquals(1, rejects())
        assertEquals(0, routines())
    }

    @Test fun twoRemindersAtOneTimeGoToTheSchedule() {
        val nine = ReminderTime(9 * 60)
        show(BuilderMode.Importing(RoutineDraft.blank("Twice").copy(
            plan = SessionPlan(name = "Twice", sets = listOf(SetPlan(repsPerSide = 3))),
            sessionsPerDay = 2, reminders = listOf(nine, nine), remindersEnabled = true)))
        compose.onNodeWithText("Save").assert(says("Choose a different time for each daily reminder.")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("HOW OFTEN").assertIsDisplayed()
        assertEquals(1, rejects())
        assertEquals(0, routines())
    }

    @Test fun addASetShakesOnceAndComesToRest() {
        show(BuilderMode.AddAnother)
        compose.onNodeWithText("Next").performClick()
        val rest = left("Add a set")
        val places = places("Add a set") { compose.onNodeWithText("Save").performClick() }
        assertTrue(places.min() < rest - 4 && places.max() > rest + 4, "$places around $rest")
        assertEquals(rest, left("Add a set"))
        assertEquals(1, rejects())
    }

    @Test fun reduceMotionLeavesOnlyTheTapInTheHand() {
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        show(BuilderMode.AddAnother)
        compose.onNodeWithText("Next").performClick()
        val rest = left("Add a set")
        assertEquals(setOf(rest), places("Add a set") { compose.onNodeWithText("Save").performClick() })
        assertEquals(1, rejects())
    }

    /// Small enough that the kinds are above the fold once the sheet is scrolled.
    @Test @Config(qualifiers = "w320dp-h480dp-mdpi")
    fun savingAnUnnamedSessionShowsTheKindsAndKeepsTheSheet() {
        show()
        compose.onNodeWithTag("effort.fingers").performScrollTo()
        compose.onNodeWithText("WHAT KIND OF SESSION").assertIsNotDisplayed()
        // A sheet is a window of its own, with its own haptics; the shake says the tap landed.
        val places = places("WHAT KIND OF SESSION") {
            compose.onNodeWithText("Save").assert(says("Choose a session kind first")).performClick()
        }
        compose.onNodeWithText("WHAT KIND OF SESSION").assertIsDisplayed()
        assertTrue(places.size > 2, "$places")
        assertEquals(0, logs())
        assertEquals(0, closed)

        compose.onNodeWithText(SessionKind.climbLimit.shortName).performClick()
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(5_000) { closed > 0 }
        assertEquals(1, logs())
    }
}
