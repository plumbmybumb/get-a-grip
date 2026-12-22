// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import run.nuri.getagrip.FakeClock
import run.nuri.getagrip.RecordingProgressorClient
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.engine.*
import run.nuri.getagrip.inertScope
import run.nuri.getagrip.store.*
import run.nuri.getagrip.ui.builder.BuilderMode
import run.nuri.getagrip.ui.builder.RoutineBuilderHost
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.LocalGripPalette
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull

/// What the builder asks about a target, and when it has nothing to ask.
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BuilderTargetChoicesTests {
    @get:Rule val compose = createComposeRule()

    private val db = GetAGripDatabase.inMemory(RuntimeEnvironment.getApplication())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val settings = SettingsStore(RuntimeEnvironment.getApplication(), settingsScope, MemoryPreferences())
    private val store = TemplateStore(RoomStoreGateway(db), DayClock(), settings, RecordingAlarmScheduler(), scope)

    /// The settings file is one for the whole test run, and a draft left in it opens in the next
    /// test that builds a routine.
    private class MemoryPreferences : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    /// The Schedule page's threshold check reads the gauge; a disconnected one.
    private val device = DeviceStore(client = RecordingProgressorClient(), scope = inertScope(), clock = FakeClock())

    @After fun close() { L10n.lookup = null; scope.cancel(); settingsScope.cancel(); db.close() }

    private val grip = GripSpec(20, FingerSet.four, GripPosition.halfCrimp)

    /// A routine being written, with a max for each hand on its first grip.
    private fun show(plan: SessionPlan, dark: Boolean = false, fontScale: Float = 1f) {
        runBlocking {
            store.recordMax(20.0, grip, side = Side.left)
            store.recordMax(22.0, grip, side = Side.right)
        }
        store.stashDraft(RoutineDraft(plan = plan))
        val context: Context = RuntimeEnvironment.getApplication()
        L10n.lookup = { context.tr(it) }
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale),
                LocalTemplateStore provides store, LocalSettingsStore provides settings,
                LocalDeviceStore provides device) {
                GetAGripTheme(darkTheme = dark) {
                    Box(Modifier.fillMaxSize().background(LocalGripPalette.current.field)) {
                        RoutineBuilderHost(mode = BuilderMode.AddAnother, onDone = {})
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /// A critical force test on file for one hand of `on`.
    private fun recordCriticalForce(on: GripSpec) {
        val result = CriticalForceResult(protocolUsed = CriticalForceProtocol.standard, criticalForceKg = 16.0,
            wPrimeKgS = 1000.0, peakKg = 38.0, endForceKg = 16.0, criticalForceReps = 19..24,
            reps = (0 until 24).map {
                CriticalForceRep(index = it, meanKg = 16.0, peakKg = 38.0, endKg = 16.0, impulseKgS = 112.0,
                    coverage = 1.0, restLoadSeconds = if (it == 23) null else 0.2)
            })
        runBlocking { store.recordCriticalForce(result, ByteArray(0), on, Side.left, null) }
    }

    private fun tr(text: String) = RuntimeEnvironment.getApplication().tr(text)

    private fun openFirstSet() {
        compose.onNodeWithText(tr("Next")).performClick()
        compose.onAllNodes(hasStateDescription(tr("Collapsed")) and hasClickAction())[0].performClick()
        compose.waitForIdle()
    }

    private fun openTarget() {
        targetRow().performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun targetRow() = compose.onNodeWithContentDescription(tr("Target load"))

    private fun chip(label: String) = compose.onNode(hasTextExactly(label) and hasClickAction())

    private fun capture(name: String) {
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val file = File("../../build/review/target-choices/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    // MARK: - A set that follows the routine

    /// "None" on a set that runs with the routine's target would be wrong, spoken or read.
    @Test fun aSetThatFollowsTheRoutinesTargetSaysRoutine() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip)), targetLoPercent = 0.2, targetHiPercent = 0.3))
        openFirstSet()
        targetRow().performScrollTo().assert(hasStateDescription("Routine"))
        compose.onNodeWithText("Routine target: 20–30", substring = true).assertExists()
        openTarget()
        chip("Routine").performScrollTo().assertIsSelected()
        chip("None").assertDoesNotExist()
        capture("routine")

        // Its own target replaces the routine's, and the chip that gives it up still says whose it is.
        chip("40–60 %").performScrollTo().performClick()
        targetRow().assert(!hasStateDescription("Routine"))
        compose.onNodeWithText("Routine target:", substring = true).assertDoesNotExist()
        chip("Routine").performClick()
        targetRow().assert(hasStateDescription("Routine"))
        compose.onNodeWithText("Routine target: 20–30", substring = true).assertExists()
    }

    @Test fun withoutARoutineTargetASetStillSaysNone() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip))))
        openFirstSet()
        targetRow().performScrollTo().assert(hasStateDescription("None"))
        openTarget()
        chip("None").performScrollTo().assertIsSelected()
        chip("Routine").assertDoesNotExist()
        capture("none")
    }

    @Config(sdk = [35], qualifiers = "fr-w360dp-h740dp-xhdpi")
    @Test fun theRoutinesTargetInFrenchInTheDark() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip)), targetLoPercent = 0.2, targetHiPercent = 0.3), dark = true)
        openFirstSet()
        openTarget()
        chip(tr("Routine")).performScrollTo()
        capture("routine-french-dark")
    }

    @Config(sdk = [35], qualifiers = "fr-w360dp-h740dp-xhdpi")
    @Test fun theRoutinesTargetInFrenchAtTheLargestText() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip)), targetLoPercent = 0.2, targetHiPercent = 0.3), fontScale = 2f)
        openFirstSet()
        openTarget()
        targetRow().performScrollTo()
        capture("routine-french-largest")
    }

    // MARK: - Critical force, only where there is one

    private val percentOfMax get() = tr("% of max")
    private val percentOfCriticalForce get() = tr("% of critical force")

    @Test fun aSetsTargetIsOfTheMaxUntilItsGripHasACriticalForce() {
        val other = GripSpec(15, FingerSet.frontTwo, GripPosition.openHand)
        recordCriticalForce(other)
        show(SessionPlan(sets = listOf(SetPlan(grip = grip, targetLoPercent = 0.2, targetHiPercent = 0.3),
            SetPlan(grip = other, targetLoPercent = 0.4, targetHiPercent = 0.6))))
        openFirstSet()
        openTarget()
        // A preset has nothing to choose between.
        compose.onNodeWithText(percentOfMax).assertDoesNotExist()
        compose.onNodeWithText("Kilograms").assertDoesNotExist()
        capture("no-critical-force-preset")
        // Under Custom kilograms are a choice, and critical force still is not.
        chip("Custom").performScrollTo().performClick()
        compose.waitForIdle()
        chip(percentOfMax).performScrollTo().assertIsSelected()
        chip("Kilograms").assertExists()
        compose.onNodeWithText(percentOfCriticalForce).assertDoesNotExist()
        capture("no-critical-force-custom")
    }

    @Test fun aGripWithACriticalForceOffersItBesideAPreset() {
        recordCriticalForce(grip)
        show(SessionPlan(sets = listOf(SetPlan(grip = grip, targetLoPercent = 0.2, targetHiPercent = 0.3))))
        openFirstSet()
        // The one set's own band opens as the routine's, so the set gets one of its own first.
        openTarget()
        compose.onNodeWithText(percentOfMax).assertDoesNotExist()
        chip("40–60 %").performScrollTo().performClick()
        chip(percentOfMax).performScrollTo().assertIsSelected()
        chip(percentOfCriticalForce).performClick()
        chip(percentOfCriticalForce).assertIsSelected()
        capture("critical-force-preset")
    }

    /// A saved choice never vanishes with the test it was made from.
    @Test fun aTargetThatUsesCriticalForceKeepsItsChipWithoutATest() {
        val set = SetPlan(grip = grip, targetLoPercent = 0.4, targetHiPercent = 0.6).withTargetBasis(TargetBasis.criticalForce)
        show(SessionPlan(sets = listOf(set, SetPlan(grip = grip, targetLoPercent = 0.2, targetHiPercent = 0.3))))
        openFirstSet()
        openTarget()
        chip(percentOfCriticalForce).performScrollTo().assertIsSelected()
        chip(percentOfMax).assertExists()
    }

    private fun openRoutineTarget() {
        compose.onNodeWithContentDescription(tr("Target load"), substring = true).performScrollTo().performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    @Test fun theRoutinesTargetIsOfTheMaxWithoutACriticalForce() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip)), targetLoPercent = 0.2, targetHiPercent = 0.3))
        openRoutineTarget()
        compose.onNodeWithTag("routine.basis.max").assertDoesNotExist()
        compose.onNodeWithTag("routine.basis.criticalForce").assertDoesNotExist()
        capture("no-critical-force-routine")
    }

    @Test fun oneTestedGripOffersCriticalForceForTheRoutine() {
        val other = GripSpec(15, FingerSet.frontTwo, GripPosition.openHand)
        recordCriticalForce(other)
        show(SessionPlan(sets = listOf(SetPlan(grip = grip), SetPlan(grip = other)), targetLoPercent = 0.2,
            targetHiPercent = 0.3))
        openRoutineTarget()
        compose.onNodeWithTag("routine.basis.max").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("routine.basis.criticalForce").performScrollTo().performClick()
        compose.onNodeWithTag("routine.basis.criticalForce").assertIsSelected()
        capture("critical-force-routine")
    }

    @Test fun aRoutineThatUsesCriticalForceKeepsItsChipWithoutATest() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip)), targetLoPercent = 0.2, targetHiPercent = 0.3,
            targetBasisRaw = TargetBasis.criticalForce.name))
        openRoutineTarget()
        compose.onNodeWithTag("routine.basis.criticalForce").performScrollTo().assertIsSelected()
    }

    @Config(sdk = [35], qualifiers = "fr-w411dp-h891dp-xhdpi")
    @Test fun customWithoutACriticalForceInFrenchInTheDark() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip))), dark = true)
        openFirstSet()
        openTarget()
        chip(tr("Custom")).performScrollTo().performClick()
        chip(percentOfMax).performScrollTo()
        capture("no-critical-force-custom-french-dark")
    }

    @Config(sdk = [35], qualifiers = "fr-w360dp-h740dp-xhdpi")
    @Test fun customWithoutACriticalForceInFrenchAtTheLargestText() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip))), fontScale = 2f)
        openFirstSet()
        openTarget()
        chip(tr("Custom")).performScrollTo().performClick()
        chip(percentOfMax).performScrollTo()
        capture("no-critical-force-custom-french-largest")
    }

    // MARK: - When to pause the clock, only with a range to leave

    private fun openSchedule() {
        repeat(2) { compose.onNodeWithText(tr("Next")).performClick() }
        compose.waitForIdle()
    }

    @Test fun pauseTheClockIsAskedOnlyWithATarget() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip)), targetLoPercent = 0.2, targetHiPercent = 0.3))
        openSchedule()
        compose.onNodeWithText("Pause the clock").performScrollTo()
        chip("Below range").performScrollTo().performClick()
        compose.onNodeWithText("Lead-in before each set").performScrollTo()
        capture("pause-the-clock")

        // Without the target the question goes, and its answer stays for the next one.
        repeat(2) { compose.onNodeWithText("Back").performClick() }
        openRoutineTarget()
        chip("None").performScrollTo().performClick()
        openSchedule()
        compose.onNodeWithText("A pull counts above").assertExists()
        compose.onNodeWithText("Pause the clock").assertDoesNotExist()
        compose.onNodeWithText("Lead-in before each set").performScrollTo()
        capture("no-pause-the-clock")

        compose.onNodeWithText("Save routine").performClick()
        compose.waitUntil(5_000) { store.routines.isNotEmpty() }
        val saved = store.routines.single().draft.plan
        assertNull(saved.targetPercentBand)
        assertEquals(TargetBandGate.below, saved.targetBandGate)
    }

    @Test fun oneSetsOwnTargetIsEnoughToAskWhenToPause() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip), SetPlan(grip = grip, targetLoKg = 8.0, targetHiKg = 9.5))))
        openSchedule()
        compose.onNodeWithText("Pause the clock").performScrollTo().assertExists()
    }

    @Config(sdk = [35], qualifiers = "fr-w411dp-h891dp-xhdpi")
    @Test fun fineTuningWithoutATargetInFrenchInTheDark() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip))), dark = true)
        openSchedule()
        compose.onNodeWithText(tr("Pause the clock")).assertDoesNotExist()
        compose.onNodeWithText(tr("Lead-in before each set")).performScrollTo()
        capture("no-pause-the-clock-french-dark")
    }
}
