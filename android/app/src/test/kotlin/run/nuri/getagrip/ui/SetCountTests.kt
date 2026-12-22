// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.
package run.nuri.getagrip.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import run.nuri.getagrip.data.WorkoutLogEntity
import run.nuri.getagrip.engine.DayStamp
import run.nuri.getagrip.engine.FingerSet
import run.nuri.getagrip.engine.GripPosition
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.HandMode
import run.nuri.getagrip.engine.PlanMath
import run.nuri.getagrip.engine.RepOutcome
import run.nuri.getagrip.engine.RepSummary
import run.nuri.getagrip.engine.RunnerEvent
import run.nuri.getagrip.engine.RunnerPhase
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SessionRunner
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.runner.SessionOutcome
import run.nuri.getagrip.ui.history.SessionDetailContent
import run.nuri.getagrip.ui.history.SessionDetailScreen
import run.nuri.getagrip.ui.runner.SessionSummaryScreen
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.GripPalette
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.theme.armedText
import run.nuri.getagrip.ui.units.WeightUnit
import run.nuri.getagrip.ui.units.WeightUnits
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

/// A set's row counts its pulls against the plan, on the finish screen and in History alike.
/// The sessions are the runner's own, on the clock alone and ended where each test says.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h820dp-notnight-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetCountTests {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val originalUnits = WeightUnits.current

    @After fun restoreUnits() { WeightUnits.current = originalUnits }

    // MARK: - Sessions

    private val threeSets = plan(6, 6, 6)

    /// So many pulls a hand in each set, hands in turn: twice as many pulls.
    private fun plan(vararg perSide: Int) = SessionPlan(name = "Daily no-hangs", handMode = HandMode.alternateEachRep,
        holdSeconds = 5, restSeconds = 5, setBreakSeconds = 10, leadInSeconds = 3,
        sets = perSide.mapIndexed { index, reps ->
            SetPlan(grip = GripSpec(20, if (index == 0) FingerSet.four else FingerSet.frontThree,
                if (index == 2) GripPosition.openHand else GripPosition.halfCrimp), repsPerSide = reps)
        })

    private fun session(plan: SessionPlan, endsWhen: (SessionRunner) -> Boolean = { false }): List<RepSummary> {
        val runner = SessionRunner(plan, timerOnly = true)
        var t = 0.0
        runner.handle(RunnerEvent.Start, t)
        while (!runner.isFinished && !endsWhen(runner)) {
            t += 0.1
            runner.handle(RunnerEvent.Tick, t)
        }
        runner.handle(RunnerEvent.Abort, t)
        return runner.results
    }

    private fun SessionRunner.hasDone(pulls: Int) = results.count { it.outcome == RepOutcome.completed } == pulls
    private val nineAndPulling = { it: SessionRunner -> it.hasDone(9) && it.phase is RunnerPhase.Working }
    private val nineAndResting = { it: SessionRunner -> it.hasDone(9) && it.phase is RunnerPhase.Resting }
    private val inTheSecondSet = { it: SessionRunner -> it.hasDone(14) && it.phase is RunnerPhase.Working }

    // MARK: - Reading it back

    private var finished: SessionOutcome? by mutableStateOf(null)
    private var past: SessionDetailContent? by mutableStateOf(null)
    private lateinit var palette: GripPalette
    private var isUp = false

    private fun start() {
        if (isUp) return
        isUp = true
        WeightUnits.current = WeightUnit.kg
        compose.setContent {
            GetAGripTheme {
                palette = LocalGripPalette.current
                Surface(Modifier.fillMaxSize(), color = palette.field) {
                    finished?.let { key(it.id) { SessionSummaryScreen(it, 1) { _, _ -> true } } }
                    past?.let { key(it.id) { SessionDetailScreen(it, onBack = {}, onExport = {}, onDelete = {}) } }
                }
            }
        }
    }

    private fun finish(plan: SessionPlan, reps: List<RepSummary>, sets: String = "Sets") {
        start()
        compose.runOnIdle {
            past = null
            finished = SessionOutcome(plan.executable, plan.name, reps, Instant.now(), Instant.now(), 0.0, 0.0,
                reps.sumOf { it.heldSeconds }, reps.count { it.outcome == RepOutcome.completed }, PlanMath.totalReps(plan),
                timerOnly = true, gaugeKind = null, didAnyWork = true, maxCandidates = emptyList(), id = UUID.randomUUID())
        }
        compose.onNodeWithContentDescription(sets).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun look(plan: SessionPlan, reps: List<RepSummary>, change: (WorkoutLogEntity) -> WorkoutLogEntity = { it }) {
        start()
        val log = change(WorkoutLogEntity.from(plan, null, plan.name, 1, reps, Instant.now().minusSeconds(900), Instant.now(),
            DayStamp.today()))
        compose.runOnIdle {
            finished = null
            past = SessionDetailContent.of(log, plan.name, reps, emptyList())
        }
        compose.waitForIdle()
    }

    private val count = Regex("\\d+/\\d+")

    /// The figures, top to bottom, in the order of the sets. "!" where one is amber.
    private fun counts(): List<String> {
        val matcher = SemanticsMatcher("a set's count") { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text?.matches(count) == true
        }
        return compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().map { node ->
            val layout = mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action!!(it) }
            val ink = layout.single().layoutInput.style.color
            assertEquals(true, ink == palette.armedText || ink == palette.inkPrimary)
            node.config[SemanticsProperties.Text].single().text + if (ink == palette.armedText) "!" else ""
        }
    }

    private fun bothSay(expected: List<String>, plan: SessionPlan, reps: List<RepSummary>) {
        finish(plan, reps)
        assertEquals(expected, counts(), "the finish screen")
        look(plan, reps)
        assertEquals(expected, counts(), "History")
    }

    // MARK: - The rule

    @Test fun aSetStoppedPartWayIsCountedAgainstItsPlan() {
        val pulling = session(threeSets, nineAndPulling)
        assertEquals(9, pulling.count { it.outcome == RepOutcome.completed })
        bothSay(listOf("9/12!"), threeSets, pulling)
        compose.onNodeWithContentDescription("${pulling.first().grip.spoken}: 9 of 12 completed").assertExists()

        bothSay(listOf("9/12!"), threeSets, session(threeSets, nineAndResting))
        // Nothing of the tenth was written down: the nine are still not all of them.
        bothSay(listOf("9/12!"), threeSets, pulling.take(9))
    }

    @Test fun onlyTheSetItStoppedInIsShort() {
        bothSay(listOf("12/12", "2/12!"), threeSets, session(threeSets, inTheSecondSet))
        // Between two sets, the pull that was next is the first of the second.
        bothSay(listOf("12/12", "0/12!"), threeSets,
            session(threeSets) { it.hasDone(12) && it.phase is RunnerPhase.Resting })
    }

    @Test fun aCompleteSessionReadsAsItDid() {
        val all = session(threeSets)
        assertEquals(36, all.size)
        bothSay(listOf("12/12", "12/12", "12/12"), threeSets, all)
    }

    @Test fun everySetHasItsOwnSize() {
        // The empty one is no set at all, and does not shift the ones behind it.
        val uneven = plan(2, 0, 5, 1)
        bothSay(listOf("4/4", "10/10", "2/2"), uneven, session(uneven))
        bothSay(listOf("4/4", "7/10!"), uneven, session(uneven) { it.hasDone(11) && it.phase is RunnerPhase.Working })
        // A set that was passed over is matched by its place, not by its turn.
        bothSay(listOf("4/4", "1/2!"), uneven, session(uneven).filter { it.setIndex != 1 }.dropLast(1))
    }

    @Test fun moreThanWasPlannedIsNeverShort() {
        val all = session(threeSets)
        bothSay(listOf("12/12", "12/12", "12/12"), plan(4, 4, 4), all)
    }

    @Test fun withoutAPlanThePullsAreAllThereIs() {
        val reps = session(threeSets, nineAndPulling)
        look(threeSets, reps) { log -> log.copy(planData = "{").also { assertNull(it.plan) } }
        assertEquals(listOf("9/10!"), counts())
        look(threeSets, reps.take(9)) { it.copy(planData = "") }
        assertEquals(listOf("9/9"), counts())
    }

    // MARK: - What it looks like

    @Test fun itFitsInLight() = pictures("light", "Sets")

    @Test @Config(qualifiers = "fr-w360dp-h640dp-night-xhdpi")
    fun itFitsInFrenchInTheDark() = pictures("small-dark-fr", "Séries")

    @Test @Config(qualifiers = "w360dp-h640dp-notnight-xhdpi")
    fun itFitsAtTheLargestText() {
        RuntimeEnvironment.setFontScale(2f)
        pictures("small-largest", "Sets")
    }

    @Test @Config(qualifiers = "w840dp-h1180dp-notnight-mdpi")
    fun itFitsOnATablet() = pictures("tablet", "Sets")

    private fun reach(count: String) {
        compose.onNodeWithText(count, useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
    }

    private fun pictures(folder: String, sets: String) {
        val reps = session(threeSets, inTheSecondSet)
        finish(threeSets, reps, sets)
        reach("2/12")
        compose.picture(compose.activity, "set-count/$folder/1-finish")
        look(threeSets, reps)
        reach("12/12")
        compose.picture(compose.activity, "set-count/$folder/2-history")
        reach("2/12")
        compose.picture(compose.activity, "set-count/$folder/3-history-stopped")
    }
}
