// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import run.nuri.getagrip.FakeClock
import run.nuri.getagrip.RecordingProgressorClient
import run.nuri.getagrip.ble.ProgressorClient
import run.nuri.getagrip.engine.FingerSet
import run.nuri.getagrip.engine.ForceSample
import run.nuri.getagrip.engine.GripPosition
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.HandMode
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.engine.ProgressorEvent
import run.nuri.getagrip.engine.RunnerEvent
import run.nuri.getagrip.engine.RunnerPhase
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.runner.RunnerSession
import run.nuri.getagrip.store.DeviceStore
import run.nuri.getagrip.store.LocalDeviceStore
import run.nuri.getagrip.ui.components.PalmGeometry
import run.nuri.getagrip.ui.components.PalmHand
import run.nuri.getagrip.ui.components.PullHandle
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.runner.RunnerLive
import run.nuri.getagrip.ui.runner.RunnerScreenBorder
import run.nuri.getagrip.ui.runner.RunnerTint
import run.nuri.getagrip.ui.runner.handShapes
import run.nuri.getagrip.ui.runner.handTint
import run.nuri.getagrip.ui.runner.runnerBorderCue
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.LightPalette
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.units.WeightUnit
import run.nuri.getagrip.ui.units.WeightUnits
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h820dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class TwoHandsRunnerTests {
    @get:Rule val compose = createComposeRule()
    private var originalUnits = WeightUnit.kg

    @Before fun usePredictableUnits() { originalUnits = WeightUnits.current; WeightUnits.current = WeightUnit.kg }
    @After fun restoreState() { WeightUnits.current = originalUnits; L10n.lookup = null }

    @Test fun everyMomentLight() = everyMoment("light")
    @Test fun everyMomentDark() = everyMoment("dark", dark = true)
    @Test @Config(qualifiers = "fr-w393dp-h820dp-xhdpi") fun everyMomentFrench() = everyMoment("french")
    @Test @Config(qualifiers = "fr-w360dp-h640dp-xhdpi") fun everyMomentFrenchSmall() = everyMoment("french-small", dark = true)
    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi") fun everyMomentSmall() = everyMoment("small")
    @Test @Config(qualifiers = "w820dp-h393dp-land-xhdpi") fun everyMomentSideways() = everyMoment("sideways")
    @Test @Config(qualifiers = "fr-w820dp-h393dp-land-xhdpi") fun everyMomentSidewaysLarge() =
        everyMoment("sideways-large", fontScale = 1.3f)
    @Test fun everyMomentLargest() = everyMoment("largest", fontScale = 2f)
    @Test @Config(qualifiers = "fr-w360dp-h740dp-xhdpi") fun everyMomentLargestFrench() = everyMoment("largest-french", fontScale = 2f)
    /// Between the two: text a step or two up, where the card keeps its place, then a window too
    /// short for that text, where the pair stays beside the word and the seconds beside the load.
    @Test @Config(qualifiers = "fr-w360dp-h740dp-xhdpi") fun everyMomentLarger() = everyMoment("larger", fontScale = 1.15f)
    @Test @Config(qualifiers = "fr-w360dp-h740dp-xhdpi") fun everyMomentLarge() = everyMoment("large", fontScale = 1.3f)
    @Test @Config(qualifiers = "fr-w360dp-h640dp-xhdpi") fun everyMomentLargeSmall() =
        everyMoment("large-small", fontScale = 1.3f, stacked = false)
    @Test fun everyMomentPinch() = everyMoment("pinch",
        secondGrip = GripSpec(30, FingerSet.four.union(FingerSet.thumb), GripPosition.pinch))
    /// An exercise somebody named: a pull handle a side, and as long a name as there can be.
    @Test fun everyMomentExercise() = everyMoment("exercise", firstGrip = exercise("Wrist flexion"),
        secondGrip = exercise("Biceps curl"))
    @Test @Config(qualifiers = "fr-w360dp-h640dp-xhdpi") fun everyMomentExerciseLongFrenchSmall() =
        everyMoment("exercise-long-french-small", dark = true, firstGrip = exercise(LONGEST), secondGrip = exercise(LONGEST_NEXT))
    @Test @Config(qualifiers = "fr-w360dp-h740dp-xhdpi") fun everyMomentExerciseLongLarge() =
        everyMoment("exercise-long-large", fontScale = 1.3f, firstGrip = exercise(LONGEST), secondGrip = exercise(LONGEST_NEXT))
    @Test @Config(qualifiers = "fr-w360dp-h740dp-xhdpi") fun everyMomentExerciseLongLargest() =
        everyMoment("exercise-long-largest", fontScale = 2f, firstGrip = exercise(LONGEST), secondGrip = exercise(LONGEST_NEXT))
    @Test @Config(qualifiers = "w820dp-h393dp-land-xhdpi") fun everyMomentExerciseLongSideways() =
        everyMoment("sideways-exercise-long", firstGrip = exercise(LONGEST), secondGrip = exercise(LONGEST_NEXT))

    @Test @Config(qualifiers = "fr-w360dp-h640dp-xhdpi") fun oneHandExerciseLong() = oneHandAtATime("one-hand-exercise-long")
    @Test @Config(qualifiers = "fr-w360dp-h740dp-xhdpi") fun oneHandExerciseLongLarge() =
        oneHandAtATime("one-hand-exercise-long-large", fontScale = 1.3f)
    @Test @Config(qualifiers = "fr-w360dp-h740dp-xhdpi") fun oneHandExerciseLongLargest() =
        oneHandAtATime("one-hand-exercise-long-largest", fontScale = 2f)
    @Test @Config(qualifiers = "fr-w360dp-h640dp-xhdpi") fun oneHandExerciseLongNoGauge() =
        oneHandAtATime("one-hand-exercise-long-no-gauge", timerOnly = true)
    @Test @Config(qualifiers = "fr-w360dp-h740dp-xhdpi") fun oneHandExerciseLongNoGaugeLarge() =
        oneHandAtATime("one-hand-exercise-long-no-gauge-large", fontScale = 1.3f, timerOnly = true)
    @Test @Config(qualifiers = "fr-w360dp-h740dp-xhdpi") fun oneHandExerciseLongNoGaugeLargest() =
        oneHandAtATime("one-hand-exercise-long-no-gauge-largest", fontScale = 2f, timerOnly = true)

    private fun exercise(name: String) = GripSpec(position = GripPosition.exercise(name)!!)

    @Test fun noGauge() = noGauge("no-gauge")
    @Test @Config(qualifiers = "fr-w360dp-h640dp-xhdpi") fun noGaugeFrenchSmall() = noGauge("no-gauge-french-small")
    @Test @Config(qualifiers = "w820dp-h393dp-land-xhdpi") fun noGaugeSideways() = noGauge("no-gauge-sideways")
    @Test @Config(qualifiers = "fr-w360dp-h640dp-xhdpi") fun noGaugeLargerSmall() = noGauge("no-gauge-larger-small", fontScale = 1.15f)
    @Test @Config(qualifiers = "fr-w360dp-h640dp-xhdpi") fun noGaugeLargeSmall() = noGauge("no-gauge-large-small", fontScale = 1.3f)
    @Test fun noGaugeLargest() = noGauge("no-gauge-largest", fontScale = 2f)
    @Test @Config(qualifiers = "fr-w360dp-h640dp-xhdpi") fun noGaugeExerciseLongSmall() =
        noGauge("no-gauge-exercise-long-small", grip = exercise(LONGEST))

    /// The two small hands and the grip stand above the ring in every phase, the word is inside
    /// it, and nothing waits for a hand to let go.
    private fun noGauge(name: String, fontScale: Float = 1f, grip: GripSpec = TwoHandsSession.FOUR) {
        TwoHandsSession(timerOnly = true, firstGrip = grip).use { h ->
            show(h, fontScale = fontScale)
            val ring = mutableListOf<Rect>()
            fun moment(step: String, word: String, nextHand: String?) {
                compose.waitForIdle()
                compose.onNodeWithTag("runner.twoHands.small").assertIsDisplayed()
                compose.onNodeWithTag("runner.twoHandsRest").assertDoesNotExist()
                val dial = compose.onNode(hasContentDescription(tr(word), substring = true) and
                    hasContentDescription("${h.session.snapshot.secondsShown}", substring = true))
                ring += dial.fetchSemanticsNode().boundsInRoot
                compose.onNodeWithText(tr(word), useUnmergedTree = true).assertIsDisplayed()
                if (nextHand != null) compose.onNodeWithText(tr(nextHand), useUnmergedTree = true).assertExists()
                assertWordsFit("runner.timerDial")
                capture("$name-$step")
            }
            moment("01-get-ready", "GET READY", "Left hand next")
            compose.runOnIdle { h.tick(9.0) }
            moment("02-left", "LEFT", null)
            compose.runOnIdle { h.tick(8.0) }
            moment("03-switch", "SWITCH", "Right hand next")
            compose.runOnIdle { h.tick(20.0) }
            moment("04-rest", "REST", "Left hand next")
            assertEquals(1, ring.toSet().size, "the ring never moves: $ring")
            repeat(3_000) {
                assertFalse(h.session.snapshot.phase is RunnerPhase.Releasing, "no gauge, nothing to wait for")
                h.tick(0.1)
            }
            assertTrue(h.session.snapshot.isFinished)
        }
    }

    /// Every other hand mode names the exercise in one row, beside its target.
    private fun oneHandAtATime(name: String, fontScale: Float = 1f, timerOnly: Boolean = false) {
        TwoHandsSession(handMode = HandMode.alternateEachRep, timerOnly = timerOnly,
            firstGrip = exercise(LONGEST), secondGrip = exercise(LONGEST_NEXT)).use { h ->
            show(h, fontScale = fontScale)
            compose.runOnIdle { if (timerOnly) h.tick(9.0) else { h.advance(5.5, 0.0); h.advance(5.0, 13.3) } }
            compose.waitForIdle()
            assertTrue(h.session.snapshot.phase is RunnerPhase.Working, "${h.session.snapshot.phase}")
            compose.assertWordsFit("runner.gripName")
            capture("$name-1-pull")
            compose.runOnIdle { if (timerOnly) h.tick(8.0) else { h.pullOut(); h.advance(1.0, 0.0) } }
            compose.waitForIdle()
            assertTrue(h.session.snapshot.phase is RunnerPhase.Resting, "${h.session.snapshot.phase}")
            compose.assertWordsFit(if (timerOnly) "runner.gripName" else "runner.restFocus")
            capture("$name-2-rest")
            if (!timerOnly) return
            compose.runOnIdle { while (h.session.snapshot.setNumber != 2) h.tick(0.1) }
            compose.waitForIdle()
            compose.assertWordsFit("runner.gripName")
            // The largest text shortens it in the notice, right under the whole name.
            if (fontScale < 1.5f) compose.assertWordsFit("runner.gripNotice")
            capture("$name-3-new-grip")
        }
    }

    /// One pass through every state of the screen. Each says its word on the layout it belongs to,
    /// in a panel that never changes size, and the image is kept for looking at.
    private fun everyMoment(name: String, dark: Boolean = false, fontScale: Float = 1f, firstGrip: GripSpec = TwoHandsSession.FOUR,
        secondGrip: GripSpec = TwoHandsSession.FRONT_TWO, stacked: Boolean = !name.startsWith("sideways")) {
        TwoHandsSession(connected = false, firstGrip = firstGrip, secondGrip = secondGrip).use { h ->
            show(h, dark, fontScale)
            val places = mutableMapOf<String, List<Rect>>()
            fun moment(step: String, word: String, nextHand: String? = null, rep: String, card: Boolean = nextHand != null) {
                compose.waitForIdle()
                val large = card && stacked
                compose.onAllNodesWithTag("runner.twoHandsRest").assertCountEquals(if (large) 1 else 0)
                compose.onAllNodesWithTag("runner.twoHands.small").assertCountEquals(if (large) 0 else 1)
                val inCard = hasAnyAncestor(hasTestTag(if (large) "runner.twoHandsRest" else "runner.twoHands.small"))
                compose.onNode(hasText(tr(word)) and inCard, useUnmergedTree = true).assertIsDisplayed()
                if (large) {
                    compose.onNodeWithTag("runner.twoHands.large").assertContentDescriptionEquals(tr(nextHand!!))
                    val grip = h.session.snapshot.grip!!
                    compose.onNodeWithTag("runner.restFocus.grip").assertTextEquals(grip.line)
                    compose.onNodeWithTag("runner.restFocus.target").assertExists()
                }
                val counters = if (fontScale >= 1.5f && large) "runner.restFocus.repCount" else "runner-rep-count"
                val shown = compose.onAllNodes((hasTestTag(counters) or hasAnyAncestor(hasTestTag(counters))) and
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
                    .fetchSemanticsNodes().joinToString("") { node -> node.config[SemanticsProperties.Text].joinToString("") { it.text } }
                assertTrue(shown.replace(" ", "").contains(rep), "$step counts $shown, expected $rep")
                // A level is something to see, never something to read out.
                compose.onAllNodes(hasContentDescription("%", substring = true)).assertCountEquals(0)
                assertWordsFit("runner.panel")
                if (fontScale < 1.5f) places[step] = listOf("runner.panel", "runner.timeBar", "runner-counters", "runner-plot")
                    .map { compose.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot }
                capture("$name-$step")
            }
            moment("00-connecting", "CONNECTING", "Left hand next", "1/2")
            compose.runOnIdle { h.client.connect(); h.advance(2.0, 0.0) }
            moment("01-get-ready", "GET READY", "Left hand next", "1/2")
            compose.runOnIdle { h.advance(4.0, 1.7) }
            moment("02-pull", tr("%s — PULL", tr("LEFT")), rep = "1/2")
            compose.runOnIdle { h.advance(6.0, 13.3) }
            moment("03-left", "LEFT", rep = "1/2")
            compose.runOnIdle { h.advance(1.0, 0.4) }
            moment("04-re-grip", "RE-GRIP", rep = "1/2")
            compose.runOnIdle { h.pullOut(); h.advance(0.1, 8.9) }
            moment("05-let-go", "LET GO", rep = "1/2")
            compose.runOnIdle { h.advance(2.1, 0.0) }
            moment("06-other-hand", tr("%s — PULL", tr("RIGHT")), rep = "1/2")
            compose.runOnIdle { h.pullOut(); h.advance(6.1, 0.0) }
            moment("07-rest", "REST", "Left hand next", "2/2")
            compose.runOnIdle { h.session.send(RunnerEvent.Pause) }
            moment("08-paused", "PAUSED", "Left hand next", "2/2")
            compose.runOnIdle { h.session.send(RunnerEvent.Resume); h.advance(15.0, 0.0); h.finishSet(); h.advance(19.0, 0.0) }
            moment("09-set-break", "SET BREAK", "Left hand next", "1/2")
            // Beside the word there is width for the badge only on its side.
            if (!stacked) compose.onAllNodes(hasText(tr("New grip"), ignoreCase = true), useUnmergedTree = true)
                .assertCountEquals(if (name.startsWith("sideways")) 1 else 0)
            compose.runOnIdle { h.advance(38.0, 0.0) }
            moment("10-get-ready-after-break", "GET READY", "Left hand next", "1/2")
            compose.runOnIdle { h.advance(6.0, 0.0); h.advance(5.0, 9.0) }
            moment("11-left-set-2", "LEFT", rep = "1/2")
            if (fontScale < 1.5f) assertEquals(1, places.values.toSet().size, "nothing under the card moves: $places")
        }
    }

    @Test fun theCountersAgreeWhileTheGaugeConnects() = countersWhileConnecting(HandMode.alternateRounds)
    @Test fun theCountersAgreeWhileTheGaugeConnectsOnTheOrdinaryScreen() = countersWhileConnecting(HandMode.alternateEachRep)

    /// Until the gauge answers, SET and REP both stand on the first pull, in figures and in words.
    private fun countersWhileConnecting(handMode: HandMode) {
        TwoHandsSession(handMode = handMode, connected = false).use { h ->
            show(h)
            for (count in listOf("runner-set-count", "runner-rep-count"))
                compose.onNode(hasText("1/2") and hasAnyAncestor(hasTestTag(count)), useUnmergedTree = true).assertIsDisplayed()
            val spoken = compose.onNodeWithTag("runner-counters").fetchSemanticsNode()
                .config[SemanticsProperties.ContentDescription].single()
            assertTrue(spoken.contains("Set 1 of 2, rep 1 of 2", ignoreCase = true), spoken)
            capture("connecting-${handMode.name}")
        }
    }

    private fun assertWordsFit(within: String) = compose.assertWordsFit(within)

    /// The grip row between the two hands is where a grip is named, so it carries the news of one.
    @Test fun withNoGaugeTheGripRowAnnouncesANewGrip() {
        TwoHandsSession(timerOnly = true).use { h ->
            show(h)
            val row = compose.onNodeWithTag("runner.twoHands.small")
            row.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            compose.runOnIdle { while (h.session.snapshot.setNumber != 2) h.tick(0.1) }
            compose.waitForIdle()
            assertTrue(h.session.snapshot.isSetBreak)
            row.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
            row.assertContentDescriptionContains(TwoHandsSession.FRONT_TWO.spoken, substring = true)
            compose.onNodeWithText(TwoHandsSession.FRONT_TWO.shortName, useUnmergedTree = true).assertIsDisplayed()
        }
    }

    // MARK: - Colour, fills and turns

    @Test fun thePhasesColourBelongsToTheHandTheWordIsAbout() {
        TwoHandsSession().use { h ->
            fun tints(): Pair<Color, Color> = with(LightPalette) {
                val tint = RunnerTint.of(h.session.snapshot, this, timerOnly = false, isConnected = true)
                handTint(h.session.snapshot, Side.left, tint, this) to handTint(h.session.snapshot, Side.right, tint, this)
            }
            val (amber, blue, grey) = with(LightPalette) { Triple(armed, bleu, calm) }
            h.advance(2.0, 0.0)
            assertEquals(grey to grey, tints(), "count-in")
            h.advance(4.0, 0.0)
            assertEquals(amber to grey, tints(), "take the load")
            h.advance(3.0, 13.0)
            assertEquals(blue to grey, tints(), "pulling")
            h.advance(1.0, 0.0)
            assertEquals(amber to grey, tints(), "slipped")
            h.pullOut()
            assertEquals(amber to grey, tints(), "let go")
            h.advance(1.0, 0.0)
            assertEquals(grey to amber, tints(), "the other hand's turn at once")
            h.session.send(RunnerEvent.Pause)
            assertEquals(grey to amber, tints(), "paused before it")
            h.session.send(RunnerEvent.Resume)
            h.pullOut()
            h.advance(1.0, 0.0)
            assertEquals(grey to grey, tints(), "rest")
        }
    }

    /// Skip pull at LET GO moves the plan on, but the hand is still on the edge until it lets go.
    @Test fun skippingAtLetGoKeepsTheLoadedHandAmberAndFull() {
        TwoHandsSession().use { h ->
            show(h)
            compose.runOnIdle {
                h.advance(5.5, 0.0)
                h.pullOut()
                h.session.send(RunnerEvent.SkipRep)
                h.sample(12.0)
            }
            assertTrue(h.session.snapshot.phase is RunnerPhase.Releasing, "${h.session.snapshot.phase}")
            assertEquals(Side.left, h.session.snapshot.handOnEdge)
            assertEquals(1f, h.session.leftRecovery)
            val tint = LightPalette.armed
            assertEquals(tint, handTint(h.session.snapshot, Side.left, tint, LightPalette))
            assertEquals(LightPalette.calm, handTint(h.session.snapshot, Side.right, tint, LightPalette))
            compose.onNode(hasText("LET GO") and hasAnyAncestor(hasTestTag("runner.twoHands.small")),
                useUnmergedTree = true).assertExists()
        }
    }

    /// A resting hand fills on screen, from the bottom, while the hand under the camera does not.
    @Test fun aRestingHandFillsFromTheBottom() {
        TwoHandsSession().use { h ->
            show(h)
            compose.runOnIdle { h.advance(5.5, 0.0); h.pullOut(); h.advance(5.0, 0.0); h.pullOut(); h.advance(4.0, 0.0) }
            compose.waitForIdle()
            val early = steel()
            compose.runOnIdle { h.advance(12.0, 0.0) }
            compose.waitForIdle()
            val late = steel()
            assertTrue(late.size > early.size * 1.3, "the fill must grow: ${early.size} to ${late.size}")
            assertTrue(late.minOf { it.second } < early.minOf { it.second }, "upwards")
            assertTrue(abs(late.maxOf { it.second } - early.maxOf { it.second }) <= 1, "from the same foot")
        }
    }

    /// The fill's own colour inside the left large hand, as (x, y).
    private fun steel(): List<Pair<Int, Int>> {
        val image = compose.onNodeWithTag("runner.twoHands.large").captureToImage().asAndroidBitmap()
        val fill = LightPalette.calm.toArgb()
        return (0 until image.width / 2 step 2).flatMap { x -> (0 until image.height).map { x to it } }
            .filter { (x, y) -> image.getPixel(x, y) == fill }
    }

    /// The bar's colour near its left end, once it has settled.
    private fun bar(): Int {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        val image = compose.onNodeWithTag("runner.timeBar").captureToImage().asAndroidBitmap()
        return image.getPixel(image.height, image.height / 2)
    }

    @Test fun theTimeBarTakesAmberForTheSwitch() {
        TwoHandsSession(timerOnly = true).use { h ->
            show(h)
            compose.runOnIdle { h.tick(16.0) }
            assertTrue(h.session.snapshot.isHandSwitch, "${h.session.snapshot.phase}")
            assertEquals(LightPalette.armed.toArgb(), bar())
        }
    }

    @Test fun theTimeBarTakesAmberForAStoppedHold() {
        TwoHandsSession().use { h ->
            show(h)
            compose.runOnIdle { h.advance(5.5, 0.0); h.advance(5.0, 13.0) }
            assertEquals(LightPalette.bleu.toArgb(), bar())
            compose.runOnIdle { h.advance(1.0, 0.0) }
            assertEquals(LightPalette.armed.toArgb(), bar())
            compose.runOnIdle { h.pullOut(); h.advance(1.0, 0.0); h.pullOut(); h.advance(1.0, 0.0) }
            assertEquals(LightPalette.calm.toArgb(), bar())
        }
    }

    @Test fun everyOtherHandModeKeepsItsOwnScreen() {
        for (mode in HandMode.entries - HandMode.alternateRounds) TwoHandsSession(handMode = mode).use { h ->
            assertFalse(h.session.snapshot.showsBothHands, "$mode")
            h.advance(5.5, 0.0)
            h.pullOut()
            h.advance(1.0, 0.0)
            assertFalse(h.session.snapshot.showsBothHands, "$mode")
            assertFalse(h.session.snapshot.isHandSwitch, "$mode")
            assertEquals(1f to 1f, h.session.leftRecovery to h.session.rightRecovery, "$mode")
        }
        TwoHandsSession(handMode = HandMode.alternateEachRep).use { h ->
            show(h)
            compose.runOnIdle { h.advance(5.5, 0.0); h.pullOut(); h.advance(1.0, 0.0) }
            compose.onNodeWithTag("runner.restFocus").assertExists()
            compose.onNodeWithTag("runner.twoHandsRest").assertDoesNotExist()
            compose.onNodeWithTag("runner.twoHands.small").assertDoesNotExist()
        }
    }

    /// **A sample redraws the hands and recomposes nothing.** Eighty readings a second move the
    /// resting hand's level through a hold; the card, the word and the hands stay composed.
    @OptIn(InternalComposeTracingApi::class)
    @Test fun aSecondOfSamplesNeverRecomposesTheHands() {
        val bodies = ConcurrentHashMap<String, AtomicInteger>()
        TwoHandsSession().use { h ->
            show(h)
            // Into the second rep, so the right hand is part-way back while the left one pulls.
            compose.runOnIdle { h.advance(5.5, 0.0); h.pullOut(); h.advance(5.5, 0.0); h.pullOut(); h.advance(20.5, 0.0); h.advance(1.0, 13.0) }
            compose.waitForIdle()
            assertTrue(h.session.snapshot.phase is RunnerPhase.Working, "${h.session.snapshot.phase}")
            val before = h.session.rightRecovery
            assertTrue(before < 0.95f, "$before")
            Composer.setTracer(object : CompositionTracer {
                override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
                    bodies.getOrPut(info.substringBefore(" (").substringAfterLast('.')) { AtomicInteger() }.incrementAndGet()
                }
                override fun traceEventEnd() = Unit
                override fun isTraceInProgress() = true
            })
            try {
                repeat(80) { compose.runOnIdle { h.sample(13.0, 0.0125) }; compose.waitForIdle() }
            } finally {
                Composer.setTracer(object : CompositionTracer {
                    override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) = Unit
                    override fun traceEventEnd() = Unit
                    override fun isTraceInProgress() = false
                })
            }
            assertTrue(h.session.rightRecovery > before, "the resting hand's level moved")
            // Two hands, and the whole second turning once: per reading would be 160.
            for (name in listOf("RunnerLive", "RunnerPanelHeader", "TwoHandsWord", "Prompt", "LiveHand", "HandFill")) {
                val count = bodies[name]?.get() ?: 0
                assertTrue(count <= 4, "$name recomposed for samples: $count")
            }
        }
    }

    // MARK: - The drawing

    @Test fun theTwoHandsMirrorAndTheThumbLiesUnderTheIndex() {
        val left = handShapes(FingerSet.frontTwo, Side.left)
        val right = handShapes(FingerSet.frontTwo, Side.right)
        assertEquals(listOf(false, false, true, true), left.map { it.second })
        assertEquals(listOf(true, true, false, false), right.map { it.second })
        assertEquals(1, (left + right).map { it.first.bottom }.toSet().size, "every finger stands on one line")

        val pinch = FingerSet.four.union(FingerSet.thumb)
        val width = PalmGeometry.handWidthDp()
        assertEquals(width, handShapes(pinch, Side.left).last().first.right)
        assertEquals(0f, handShapes(pinch, Side.right).last().first.left)
        assertEquals(5, handShapes(pinch, Side.left).count { it.second })
    }

    /// Something with no fingers is a pull handle a side, in the hand's own box, and its bar is
    /// what fills.
    @Test fun nothingToHoldWithIsOnePullHandle() {
        val bar = handShapes(FingerSet(0), Side.left).single()
        assertTrue(bar.second)
        assertEquals(bar, handShapes(FingerSet(0), Side.right).single())
        assertEquals(PullHandle.bar(Rect(0f, 0f, PalmGeometry.handWidthDp(), PalmGeometry.BAR_LENGTH)), bar.first,
            "the size of a hand")
    }

    /// Its bar fills from left to right in both places, and the cords keep their colour.
    @Test fun aRestingHandlesBarFillsFromTheLeft() {
        TwoHandsSession(firstGrip = exercise("Wrist flexion")).use { h ->
            show(h)
            compose.runOnIdle { h.advance(5.5, 0.0); h.pullOut(); h.advance(5.0, 0.0); h.pullOut(); h.advance(4.0, 0.0) }
            compose.waitForIdle()
            val early = steel()
            compose.runOnIdle { h.advance(12.0, 0.0) }
            compose.waitForIdle()
            val late = steel()
            // The bar's middle line, then the point the cords meet at.
            val foot = early.maxOf { it.second }
            val head = early.minOf { it.second }
            val line = foot - (foot - head) / 5
            fun filled(ink: List<Pair<Int, Int>>) = ink.filter { it.second == line }.map { it.first }
            assertEquals(filled(early).min(), filled(late).min(), "from the same end")
            assertTrue(filled(late).size > filled(early).size * 1.3, "the fill must grow: ${filled(early).size} to ${filled(late).size}")
            assertTrue(filled(late).max() > filled(early).max(), "to the right")
            assertEquals(early.count { it.second < head + 20 }, late.count { it.second < head + 20 }, "the cords stay")
        }
    }

    private fun tr(text: String, vararg args: Any) = L10n.tr(text, *args)

    private fun show(h: TwoHandsSession, dark: Boolean = false, fontScale: Float = 1f) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        L10n.lookup = { context.tr(it) }
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale), LocalDeviceStore provides h.device) {
                GetAGripTheme(darkTheme = dark) {
                    Box(Modifier.fillMaxSize().background(LocalGripPalette.current.field)) {
                        RunnerLive(h.session, timerOnly = h.session.timerOnly)
                        val snapshot = h.session.snapshot
                        val running = (snapshot.phase as? RunnerPhase.Paused)?.before ?: snapshot.phase
                        snapshot.grip?.let { grip ->
                            PalmHand(grip = grip, newGripID = snapshot.newGripID,
                                holdsGripCueForRest = snapshot.gripChangesNext, side = snapshot.side ?: Side.both,
                                isActive = running !is RunnerPhase.Resting,
                                restFocus = !h.session.timerOnly && snapshot.showsRestFocus,
                                modifier = Modifier.align(Alignment.TopCenter))
                        }
                        RunnerScreenBorder(runnerBorderCue(snapshot, h.session.timerOnly, true), Modifier.matchParentSize())
                    }
                }
            }
        }
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val output = File("../../build/review/two-hands/$name.png").canonicalFile
        output.parentFile?.mkdirs()
        output.outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap()
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}

/// Every word in there is whole: no ellipsis, no clipped line, no word broken in two.
internal fun ComposeTestRule.assertWordsFit(within: String) {
    // On its side a phone has no room for the counters under the panel, in any hand mode.
    val nodes = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and
        hasAnyAncestor(hasTestTag(within)) and SemanticsMatcher("is laid out") { node ->
            node.size.height > 0 && generateSequence(node) { it.parent }.all { it.layoutInfo.isPlaced } }, useUnmergedTree = true)
    val count = nodes.fetchSemanticsNodes().size
    assertTrue(count > 0, within)
    repeat(count) { index ->
        val layouts = mutableListOf<TextLayoutResult>()
        nodes[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val result = layouts.single()
        val text = result.layoutInput.text.text
        assertFalse(result.didOverflowHeight || (0 until result.lineCount).any(result::isLineEllipsized), "clipped: $text")
        for (line in 1 until result.lineCount) {
            val at = result.getLineStart(line)
            assertTrue(text[at - 1].isWhitespace() || text[at - 1] in "·—-–", "broken inside a word: $text")
        }
    }
}

/// Thirty-two characters each, the most a name can have.
private const val LONGEST = "Flexion du poignet avec un halte"
private const val LONGEST_NEXT = "Rotation externe épaule élastiqu"

/// A routine that rests after both hands, driven by samples: 10 s on, 20 s after the pair, a 60 s
/// break with a 5 s lead-in, and a second set on another grip.
@OptIn(ExperimentalCoroutinesApi::class)
internal class TwoHandsSession(
    handMode: HandMode = HandMode.alternateRounds,
    firstGrip: GripSpec = FOUR,
    secondGrip: GripSpec = FRONT_TWO,
    timerOnly: Boolean = false,
    connected: Boolean = true,
    reps: Int = 2,
) : AutoCloseable {
    val clock = FakeClock()
    private val scope = CoroutineScope(UnconfinedTestDispatcher(TestCoroutineScheduler()))
    val client = RecordingProgressorClient()
    /// The session asks for the gauge itself; this one answers only when the test says so.
    private val silent = object : ProgressorClient by client { override fun connect() = Unit }
    val device = DeviceStore(if (connected) client else silent, scope = scope, clock = clock)
        .also { if (connected) client.connect() }
    val session = RunnerSession(
        plan = SessionPlan(name = "Two hands", sets = listOf(
            SetPlan(grip = firstGrip, repsPerSide = reps,
                targetLoKg = 12.5, targetHiKg = 14.0),
            SetPlan(grip = secondGrip, repsPerSide = reps, targetLoKg = 8.0, targetHiKg = 9.5),
        ), handMode = handMode, holdSeconds = 10, restSeconds = 20, setBreakSeconds = 60, leadInSeconds = 5),
        routineName = "Two hands", device = device, scope = scope, clock = clock, timerOnly = timerOnly,
    ).also { it.begin() }
    private var micros = 0u

    fun sample(kg: Double, seconds: Double = 0.1) {
        clock.uptime += seconds
        clock.wall += seconds
        micros += (seconds * 1e6).toUInt()
        client.emit(ProgressorEvent.Sample(ForceSample(kg, micros)))
        session.tickNow()
    }

    fun advance(seconds: Double, kg: Double) = repeat((seconds * 10).toInt()) { sample(kg) }

    /// The clock alone, for a session with no gauge.
    fun tick(seconds: Double) = repeat((seconds * 10).toInt()) {
        clock.uptime += 0.1; clock.wall += 0.1; session.tickNow()
    }

    /// Pull until the hold is recorded and the screen says LET GO.
    fun pullOut() {
        val kg = session.snapshot.targetBand?.let { (it.start + it.endInclusive) / 2 } ?: 10.0
        repeat(400) { if (session.snapshot.phase !is RunnerPhase.Releasing) sample(kg) }
        assertTrue(session.snapshot.phase is RunnerPhase.Releasing, "${session.snapshot.phase}")
    }

    /// Every pull left in this set, up to its break.
    fun finishSet() {
        while (true) {
            repeat(400) { if (session.snapshot.phase !is RunnerPhase.Armed) sample(0.0) }
            pullOut()
            sample(0.0)
            if (session.snapshot.isSetBreak) return
        }
    }

    override fun close() { session.end(); scope.cancel() }

    companion object {
        val FOUR = GripSpec(20, FingerSet.four, GripPosition.halfCrimp)
        val FRONT_TWO = GripSpec(15, FingerSet.frontTwo, GripPosition.halfCrimp)
    }
}
