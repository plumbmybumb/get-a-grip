// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.content.Context
import android.graphics.Bitmap
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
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
import run.nuri.getagrip.ui.builder.RoutineTargetKind
import run.nuri.getagrip.ui.builder.RoutineTargetRow
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.units.WeightUnit
import run.nuri.getagrip.ui.units.WeightUnits
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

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

    @After fun close() { L10n.lookup = null; WeightUnits.current = WeightUnit.kg; scope.cancel(); settingsScope.cancel(); db.close() }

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
        chip("kg").assertDoesNotExist()
        capture("no-critical-force-preset")
        // Under Custom kilograms are a choice, and critical force still is not.
        chip("Custom").performScrollTo().performClick()
        compose.waitForIdle()
        chip(percentOfMax).performScrollTo().assertIsSelected()
        chip("kg").assert(hasContentDescription("Kilograms"))
        compose.onNodeWithText(percentOfCriticalForce).assertDoesNotExist()
        capture("no-critical-force-custom")
    }

    @Test fun aGripWithACriticalForceOffersItBesideAPreset() {
        recordCriticalForce(grip)
        show(SessionPlan(sets = listOf(SetPlan(grip = grip)), targetLoPercent = 0.2, targetHiPercent = 0.3))
        openFirstSet()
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
        kind(RoutineTargetKind.PercentOfMax).assertIsSelected()
        kind(RoutineTargetKind.PercentOfCriticalForce).assertDoesNotExist()
        capture("no-critical-force-routine")
    }

    @Test fun oneTestedGripOffersCriticalForceForTheRoutine() {
        val other = GripSpec(15, FingerSet.frontTwo, GripPosition.openHand)
        recordCriticalForce(other)
        show(SessionPlan(sets = listOf(SetPlan(grip = grip), SetPlan(grip = other)), targetLoPercent = 0.2,
            targetHiPercent = 0.3))
        openRoutineTarget()
        kind(RoutineTargetKind.PercentOfMax).performScrollTo().assertIsSelected()
        kind(RoutineTargetKind.PercentOfCriticalForce).performScrollTo().performClick()
        kind(RoutineTargetKind.PercentOfCriticalForce).assertIsSelected()
        chip("20–30 %").assertIsSelected()
        capture("critical-force-routine")
    }

    @Test fun aRoutineThatUsesCriticalForceKeepsItsChipWithoutATest() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip)), targetLoPercent = 0.2, targetHiPercent = 0.3,
            targetBasisRaw = TargetBasis.criticalForce.name))
        openRoutineTarget()
        kind(RoutineTargetKind.PercentOfCriticalForce).performScrollTo().assertIsSelected()
        // Left for another kind, there is nothing on file to come back to.
        kind(RoutineTargetKind.Weight).performScrollTo().performClick()
        kind(RoutineTargetKind.PercentOfCriticalForce).assertDoesNotExist()
    }

    // MARK: - The routine's target asks its kind, then how much

    private fun kind(kind: RoutineTargetKind) = compose.onNodeWithTag("routine.target.${kind.name}")

    private fun choose(kind: RoutineTargetKind) {
        kind(kind).performScrollTo().performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    private fun routineTarget(value: String) =
        compose.onNodeWithContentDescription("${tr("Target load")}, $value", substring = true)

    private fun amount(title: String, value: String) =
        compose.onNodeWithContentDescription("$title, $value. Double tap to type a value.")

    private fun type(title: String, value: String) {
        compose.onNodeWithContentDescription("$title, ", substring = true).performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and isFocused()).performTextInput(value)
        compose.onNode(hasSetTextAction() and isFocused()).performImeAction()
        compose.waitForIdle()
    }

    private fun save(): SessionPlan {
        while (compose.onAllNodesWithText(tr("Save routine")).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithText(tr("Next")).performClick()
            compose.waitForIdle()
        }
        compose.onNodeWithText(tr("Save routine")).performClick()
        compose.waitUntil(5_000) { store.routines.isNotEmpty() }
        return store.routines.single().draft.plan
    }

    @Test fun theRoutinesTargetIsTwoShortQuestions() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip))))
        openRoutineTarget()
        kind(RoutineTargetKind.None).performScrollTo().assertIsSelected()
        chip("20–30 %").assertDoesNotExist()
        compose.onNodeWithText("From").assertDoesNotExist()
        capture("routine-kind-none")

        choose(RoutineTargetKind.PercentOfMax)
        chip("20–30 %").performScrollTo().assertIsSelected()
        compose.onNodeWithText("From").assertDoesNotExist()
        capture("routine-kind-percent")
        chip("Custom").performScrollTo().performClick()
        compose.waitForIdle()
        chip("Custom").assertIsSelected()
        chip("20–30 %").assertIsNotSelected()
        compose.onNodeWithContentDescription("Increase From").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Decrease From").performClick()
        // Back on a preset's numbers, the steppers stay under the finger.
        amount("From", "20 %").assertExists()
        capture("routine-kind-percent-custom")

        choose(RoutineTargetKind.Weight)
        chip("20–30 %").assertDoesNotExist()
        amount("From", "10.0 kg").assertExists()
        amount("To", "15.0 kg").performScrollTo()
        routineTarget("10.0–15.0").assertExists()
        capture("routine-kind-kilograms")

        // A percentage starts over: the custom steppers do not come back with it.
        choose(RoutineTargetKind.PercentOfMax)
        chip("20–30 %").performScrollTo().assertIsSelected()
        compose.onNodeWithText("From").assertDoesNotExist()

        choose(RoutineTargetKind.None)
        routineTarget("None").assertExists()
        assertNull(save().sets.single().targetBand)
    }

    @Test fun fromAndToPushEachOther() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip)), targetLoKg = 10.0, targetHiKg = 10.5))
        openRoutineTarget()
        val up = compose.onNodeWithContentDescription("Increase From").performScrollTo()
        up.performClick()
        amount("From", "10.5 kg").assertExists()
        amount("To", "10.5 kg").assertExists()
        up.performClick()
        amount("From", "11.0 kg").assertExists()
        amount("To", "11.0 kg").assertExists()
        // A number typed below From takes From down with it.
        type("To", "7,3")
        amount("From", "7.3 kg").assertExists()
        amount("To", "7.3 kg").assertExists()
        // The ends of what can be asked for.
        type("From", "0")
        amount("From", "0.5 kg").assertExists()
        compose.onNodeWithContentDescription("Decrease From").assertIsNotEnabled()
        type("From", "900")
        amount("To", "250.0 kg").assertExists()
        compose.onNodeWithContentDescription("Increase To").assertIsNotEnabled()
        // The kind already chosen changes nothing.
        choose(RoutineTargetKind.Weight)
        amount("From", "250.0 kg").assertExists()
        assertEquals(250.0..250.0, save().sets.single().targetBand)
    }

    @Test fun aPoundsUserTypesPoundsAndTheyAreStoredExactly() {
        WeightUnits.current = WeightUnit.lb
        show(SessionPlan(sets = listOf(SetPlan(grip = grip))))
        openRoutineTarget()
        chip("kg").assertDoesNotExist()
        chip("lb").performScrollTo().assert(hasContentDescription("Pounds")).performClick()
        compose.waitForIdle()
        amount("From", "25.0 lb").assertExists()
        amount("To", "35.0 lb").assertExists()
        compose.onNodeWithContentDescription("Increase To").performScrollTo().performClick()
        amount("To", "36.0 lb").assertExists()
        type("From", "22.5")
        capture("routine-kind-pounds")
        val band = save().sets.single().targetBand!!
        assertEquals(22.5 * WeightUnit.KG_PER_LB, band.start)
        assertEquals(36 * WeightUnit.KG_PER_LB, band.endInclusive)
    }

    @Test fun setsFollowTheRoutinesKilogramsUnlessTheyHaveTheirOwn() {
        val own = SetPlan(grip = grip, targetLoPercent = 0.4, targetHiPercent = 0.6)
        show(SessionPlan(sets = listOf(SetPlan(grip = grip), own), targetLoKg = 10.0, targetHiKg = 15.0))
        openRoutineTarget()
        kind(RoutineTargetKind.Weight).performScrollTo().assertIsSelected()
        openFirstSet()
        targetRow().performScrollTo().assert(hasStateDescription("Routine"))
        compose.onNodeWithText("Routine target: 10.0–15.0\u00A0kg.").performScrollTo().assertExists()
        compose.onNodeWithText("· 10.0–15.0\u00A0kg", substring = true).assertExists()
        compose.onNodeWithText("· 40–60 %", substring = true).assertExists()
        openTarget()
        chip("Routine").performScrollTo().assertIsSelected()
        capture("set-follows-kilograms")
        // No max on file is missed by a typed weight, and there is a range to leave.
        compose.onNodeWithText("Next").performClick()
        compose.onNodeWithText("Pause the clock").performScrollTo().assertExists()
        val saved = save()
        assertNull(saved.targetBand)
        assertEquals(10.0..15.0, saved.sets[0].targetBand)
        assertNull(saved.sets[1].targetBand)
        assertEquals(0.4..0.6, saved.sets[1].targetPercentBand)
    }

    @Test fun changingTheRoutinesTargetLeavesASetsOwn() {
        val own = SetPlan(grip = grip, targetLoKg = 8.0, targetHiKg = 9.5)
        show(SessionPlan(sets = listOf(SetPlan(grip = grip), own), targetLoPercent = 0.2, targetHiPercent = 0.3))
        openRoutineTarget()
        chip("40–60 %").performScrollTo().performClick()
        choose(RoutineTargetKind.Weight)
        compose.onNodeWithContentDescription("Increase To").performScrollTo().performClick()
        val saved = save()
        assertEquals(listOf(10.0..15.5, 8.0..9.5), saved.sets.map { it.targetBand })
    }

    /// With none of its own, the routine is choosing one for every set.
    @Test fun theRoutinesFirstTargetIsEverySets() {
        val sets = listOf(SetPlan(grip = grip), SetPlan(grip = grip, targetLoKg = 8.0, targetHiKg = 9.5))
        show(SessionPlan(sets = sets))
        routineTarget("Per set").assertExists()
        openRoutineTarget()
        choose(RoutineTargetKind.PercentOfMax)
        val saved = save()
        assertTrue(saved.sets.none { it.hasTarget })
        assertEquals(listOf(0.2..0.3, 0.2..0.3), saved.sets.map { it.targetPercentBand })
    }

    /// There is a max on file, so a set on its own would start as a percentage.
    @Test fun aSetsCustomTargetStartsFromTheRoutinesKilograms() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip), SetPlan(grip = grip)), targetLoKg = 42.0, targetHiKg = 47.5))
        openFirstSet()
        openTarget()
        chip("Custom").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("target.unit.Kilograms").performScrollTo().assertIsSelected()
        amount("Lower bound", "42.0 kg").performScrollTo()
        amount("Upper bound", "47.5 kg").performScrollTo()
        capture("set-custom-from-routine-kilograms")
        type("Upper bound", "50")
        assertEquals(listOf(42.0..50.0, 42.0..47.5), save().sets.map { it.targetBand })
    }

    // MARK: - From and To, held and rescued

    /// Every repeat of a held press starts from the one before it, not from the first touch.
    @Test fun holdingAStepperKeepsStepping() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip)), targetLoKg = 10.0, targetHiKg = 15.0))
        openRoutineTarget()
        hold("Increase From", 3_000)
        val pushed = store.draftBand { targetBand }
        assertTrue(pushed.start > 15.0, "$pushed")
        assertEquals(pushed.start, pushed.endInclusive, "From takes To along")
        hold("Decrease To", 3_000)
        val back = store.draftBand { targetBand }
        assertTrue(back.endInclusive < pushed.start - 5, "$back")

        choose(RoutineTargetKind.PercentOfMax)
        chip("Custom").performScrollTo().performClick()
        compose.waitForIdle()
        hold("Increase To", 2_000)
        val percentage = store.draftBand { targetPercentBand }
        assertTrue(percentage.endInclusive > 0.4, "$percentage")
        hold("Decrease From", 3_000)
        assertEquals(0.01..percentage.endInclusive, store.draftBand { targetPercentBand }, "down to the last percent")
    }

    /// Down for `millis`, and nothing more once the finger is up.
    private fun hold(button: String, millis: Long) {
        val node = compose.onNodeWithContentDescription(button).performScrollTo()
        node.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(millis)
        node.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    /// What the draft on screen holds, by way of the rescue it is written to.
    private fun TemplateStore.draftBand(
        band: SessionPlan.() -> ClosedFloatingPointRange<Double>?,
    ): ClosedFloatingPointRange<Double> = restoreDraft()!!.plan.band()!!

    @Test fun aRescuedPercentageNoPresetHoldsIsCustom() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip)), targetLoPercent = 0.17, targetHiPercent = 0.22))
        openRoutineTarget()
        assertCustom("17 %", "22 %")
        capture("routine-kind-percent-rescued")
    }

    /// However it comes by one, and while it is already open.
    @Test fun aPercentageNoPresetHoldsIsCustomWheneverItArrives() {
        var band by mutableStateOf(0.2..0.3)
        compose.setContent {
            GetAGripTheme {
                RoutineTargetRow(kind = RoutineTargetKind.PercentOfMax, lo = band.start, hi = band.endInclusive,
                    loKg = null, hiKg = null) { band = it }
            }
        }
        routineTarget("20–30 %").performClick()
        chip("20–30 %").assertIsSelected()
        chip("Custom").assertIsNotSelected()
        compose.onNodeWithText("From").assertDoesNotExist()
        band = 0.17..0.22
        compose.waitForIdle()
        assertCustom("17 %", "22 %")
        chip("40–60 %").performClick()
        chip("Custom").assertIsNotSelected()
    }

    private fun assertCustom(from: String, to: String) {
        chip("Custom").assertIsSelected()
        for (label in listOf("15–25 %", "20–30 %", "40–60 %", "80–100 %")) chip(label).assertIsNotSelected()
        amount("From", from).assertExists()
        amount("To", to).assertExists()
    }

    /// The target is asked on the first page, before there is a set to put it on.
    @Test fun aRescuedDraftKeepsATargetChosenBeforeAnySet() {
        show(SessionPlan(targetLoKg = 12.0, targetHiKg = 14.0))
        routineTarget("12.0–14.0").assertExists()
        compose.onNodeWithText("Next").performClick()
        compose.onNodeWithText("Add a set").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("· 12.0–14.0\u00A0kg", substring = true).assertExists()
        assertEquals(12.0..14.0, save().sets.single().targetBand)
    }

    @Test fun aRescuedDraftKeepsAPercentageChosenBeforeAnySet() {
        show(SessionPlan(targetLoPercent = 0.4, targetHiPercent = 0.6))
        routineTarget("40–60 %").assertExists()
    }

    /// The whole row, every kind, with the widest numbers it can hold.
    private fun assertEveryWordIsWhole(fontScale: Float) {
        recordCriticalForce(grip)
        show(SessionPlan(sets = listOf(SetPlan(grip = grip))), fontScale = fontScale)
        openRoutineTarget()
        for (choice in RoutineTargetKind.entries) {
            choose(choice)
            if (choice == RoutineTargetKind.Weight) {
                type(tr("To"), "250")
                type(tr("From"), "249,5")
            }
            compose.assertWordsFit("routine.target")
            capture("routine-kind-french-${fontScale.toInt()}x-${choice.name}")
        }
    }

    @Config(sdk = [35], qualifiers = "fr-w360dp-h640dp-xhdpi")
    @Test fun theRoutinesTargetIsWholeInFrenchOnASmallScreen() = assertEveryWordIsWhole(1f)

    @Config(sdk = [35], qualifiers = "fr-w360dp-h640dp-xhdpi")
    @Test fun theRoutinesTargetIsWholeInFrenchAtTheLargestText() = assertEveryWordIsWhole(2f)

    @Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
    @Test fun aHundredKilogramsIsWholeAtTheLargestText() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip)), targetLoKg = 100.0, targetHiKg = 120.0), fontScale = 2f)
        openRoutineTarget()
        amount("From", "100.0 kg").assertExists()
        compose.assertWordsFit("routine.target")
        // The words and the glyph buttons, each on ground of its own and inside the row.
        val row = compose.onNodeWithTag("routine.target").fetchSemanticsNode().boundsInRoot
        val parts = compose.onAllNodes(hasAnyAncestor(hasTestTag("routine.target")) and
            (SemanticsMatcher.keyIsDefined(SemanticsProperties.Text) or hasContentDescription("Increase", substring = true) or
                hasContentDescription("Decrease", substring = true)), useUnmergedTree = true)
            .fetchSemanticsNodes().map { it.config.toString() to Rect(it.positionInRoot, it.size.toSize()) }
        assertTrue(parts.size >= 14, "${parts.size}")
        for ((index, part) in parts.withIndex()) {
            assertTrue(part.second.left >= row.left && part.second.right <= row.right, "outside: $part")
            for (other in parts.drop(index + 1)) assertFalse(part.second.overlaps(other.second), "$part over $other")
        }
        amount("To", "120.0 kg").performScrollTo()
        capture("routine-kind-kilograms-largest")
    }

    /// None, the max, the weight, and the longest words last on a row of their own.
    @Test fun theCriticalForceStandsLastAndOnOneLine() {
        recordCriticalForce(grip)
        show(SessionPlan(sets = listOf(SetPlan(grip = grip))))
        openRoutineTarget()
        fun bounds(kind: RoutineTargetKind) = kind(kind).fetchSemanticsNode().let { it.positionInRoot to it.size }
        val (none, max, weight, force) = RoutineTargetKind.entries.map(::bounds)
        assertEquals(none.first.y, max.first.y)
        assertEquals(none.first.y, weight.first.y)
        assertTrue(none.first.x < max.first.x && max.first.x < weight.first.x)
        assertTrue(force.first.y > none.first.y)
        assertEquals(none.first.x, force.first.x)
        assertEquals(weight.first.x + weight.second.width, force.first.x + force.second.width)
        assertEquals(none.second.height, force.second.height, "one line")
        kind(RoutineTargetKind.Weight).assert(hasContentDescription("Kilograms"))
        kind(RoutineTargetKind.PercentOfMax).assert(hasContentDescription(percentOfMax))
    }

    // MARK: - What opens is brought into view

    private fun page() = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        .fetchSemanticsNode()

    private fun scrolled() = page().config[SemanticsProperties.VerticalScrollAxisRange].value()

    /// At the top of the page, or the page is at its end.
    private fun assertRowIsAsHighAsItGoes(what: String) {
        val range = page().config[SemanticsProperties.VerticalScrollAxisRange]
        val top = compose.onNodeWithTag("routine.target").fetchSemanticsNode().positionInRoot.y - page().positionInRoot.y
        assertTrue(range.value() == range.maxValue() || top in 0f..with(compose.density) { 8.dp.toPx() },
            "$what: $top from the top, ${range.value()} of ${range.maxValue()}")
    }

    private fun assertTheRowComesUpThePage() {
        show(SessionPlan(sets = listOf(SetPlan(grip = grip))))
        assertEquals(0f, scrolled())
        // Tapped where it stands: `performScrollTo` would do the page's work for it.
        fun tap(node: SemanticsNodeInteraction) {
            node.performClick()
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
        }
        tap(routineTarget("None"))
        assertRowIsAsHighAsItGoes("opened")
        kind(RoutineTargetKind.Weight).assertIsDisplayed()
        tap(kind(RoutineTargetKind.PercentOfMax))
        assertRowIsAsHighAsItGoes("percentage")
        chip("80–100 %").assertIsDisplayed()
        tap(chip("Custom"))
        assertRowIsAsHighAsItGoes("custom")
        capture("routine-revealed")

        // Shrinking and closing leave the page where it is, or where it now ends.
        val before = scrolled()
        tap(kind(RoutineTargetKind.None))
        assertTrue(scrolled() <= before)
        val shut = scrolled()
        tap(routineTarget("None"))
        assertTrue(scrolled() <= shut)
    }

    @Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
    @Test fun whatOpensComesUpThePage() = assertTheRowComesUpThePage()

    @Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
    @Test fun whatOpensComesUpThePageWithReducedMotion() {
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        assertTheRowComesUpThePage()
    }

    /// Every control of the row answers a finger over at least 48 dp.
    @Test fun theRoutinesTargetIsEasyToHit() {
        recordCriticalForce(grip)
        show(SessionPlan(sets = listOf(SetPlan(grip = grip))))
        openRoutineTarget()
        fun assertReach(what: String, node: SemanticsNodeInteraction) {
            val reach = node.performScrollTo().fetchSemanticsNode().touchBoundsInRoot
            val floor = with(compose.density) { 48.dp.toPx() }
            assertTrue(reach.height >= floor && reach.width >= floor, "$what: $reach")
        }
        assertReach("header", routineTarget("None"))
        for (choice in RoutineTargetKind.entries) assertReach(choice.name, kind(choice))
        choose(RoutineTargetKind.PercentOfMax)
        for (label in listOf("15–25 %", "Custom")) assertReach(label, chip(label))
        choose(RoutineTargetKind.Weight)
        assertReach("From", amount("From", "10.0 kg"))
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
