// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.
package run.nuri.getagrip.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import run.nuri.getagrip.engine.*
import run.nuri.getagrip.runner.SessionOutcome
import run.nuri.getagrip.ui.runner.SessionSummaryScreen
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.InstrumentSurface
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.units.WeightUnit
import run.nuri.getagrip.ui.units.WeightUnits
import java.time.Instant

/// The Left / Right card on the finish screen: inside Sets, only when both hands pulled, and
/// without a kilogram in it when no gauge was there. History's copy is `SessionDetailFlowTests`.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SessionHandsCardTests {
    @get:Rule val compose = createComposeRule()
    private val originalUnits = WeightUnits.current
    private val plan = RoutineDraft.starter.plan

    @After fun restoreUnits() { WeightUnits.current = originalUnits }

    /// The starter routine ended on its tenth pull: nine finished of 36.
    private fun stopped(measured: Boolean = true, plan: SessionPlan = this.plan): SessionOutcome {
        val reps = PlanMath.sequence(plan).take(10).mapIndexed { index, slot ->
            val peak = if (measured) (if (slot.side == Side.left) 24.0 else 21.5) + index % 3 else 0.0
            RepSummary(slot.setIndex, slot.repIndex, slot.side, slot.grip, slot.holdSeconds,
                heldSeconds = if (index == 9) 4.0 else slot.holdSeconds.toDouble(), peakKg = peak,
                avgKg = if (measured) peak - 2 else 0.0,
                outcome = if (index == 9) RepOutcome.aborted else RepOutcome.completed)
        }
        val held = reps.sumOf { it.heldSeconds }
        return SessionOutcome(plan, "Daily no-hangs", reps, Instant.now(), Instant.now(), reps.maxOf { it.peakKg },
            reps.sumOf { it.avgKg * it.heldSeconds } / held, held, reps.count { it.outcome == RepOutcome.completed },
            PlanMath.totalReps(plan), !measured, if (measured) GaugeKind.progressor else null, true, emptyList(),
            id = java.util.UUID.randomUUID())
    }

    private var fontScale by mutableStateOf(1f)
    private var dark by mutableStateOf(false)
    private var outcome by mutableStateOf<SessionOutcome?>(null)

    private fun show(first: SessionOutcome) {
        WeightUnits.current = WeightUnit.kg
        outcome = first
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                GetAGripTheme(darkTheme = dark) {
                    InstrumentSurface(color = LocalGripPalette.current.field) {
                        SessionSummaryScreen(outcome!!, 1) { _, _ -> true }
                    }
                }
            }
        }
    }

    private fun openSets(word: String = "Sets") {
        compose.onNodeWithContentDescription(word).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun row(hand: String) = compose.onNodeWithContentDescription("$hand, ", substring = true)

    @Test fun handsOpenWithTheSetsAndAddUpToTheSession() {
        show(stopped())
        compose.onNodeWithContentDescription("9 of 36 pulls completed, 94 seconds under tension, peak 26.0 kilograms").assertIsDisplayed()
        row("Left hand").assertDoesNotExist()
        openSets()
        row("Left hand").performScrollTo().assertIsDisplayed()
            .assertContentDescriptionEquals("Left hand, 5 pulls, 50 seconds under tension, Average 23.0 kilograms, peak 26.0 kilograms")
        row("Right hand").performScrollTo().assertIsDisplayed()
            .assertContentDescriptionContains("4 pulls, 44 seconds under tension", substring = true)
    }

    @Test fun noGaugeShowsNoLoad() {
        show(stopped(measured = false))
        openSets()
        row("Left hand").assertContentDescriptionEquals("Left hand, 5 pulls, 50 seconds under tension")
        compose.onAllNodes(anyText("kg") or anyText("kilogram")).assertCountEquals(0)
    }

    @Test fun oneHandOrBothTogetherHaveNoCard() {
        show(stopped(plan = plan.copy(handMode = HandMode.bothHands)))
        openSets()
        row("Left hand").assertDoesNotExist()
        row("Right hand").assertDoesNotExist()
        // One hand after the other, ended before the second had its turn.
        val oneHand = stopped().let { it.copy(results = it.results.filter { rep -> rep.side == Side.left }) }
        compose.runOnUiThread { outcome = oneHand }
        compose.waitForIdle()
        row("Left hand").assertDoesNotExist()
    }

    @Test fun screenshotsEnglish() = sweep("en", "Sets", "Right hand")

    @Test
    @Config(qualifiers = "fr-w360dp-h740dp-xhdpi")
    fun screenshotsFrench() = sweep("fr", "Séries", "Main droite")

    private fun sweep(language: String, sets: String, right: String) {
        show(stopped())
        openSets(sets)
        for (measured in listOf(true, false)) for (scale in listOf(1f, 1.3f, 2f)) {
            compose.runOnUiThread { outcome = stopped(measured); fontScale = scale; dark = scale == 1.3f }
            compose.waitForIdle()
            row(right).performScrollTo()
            compose.onAllNodes(hasScrollAction()).onFirst().performTouchInput { swipeUp(startY = centerY, endY = centerY - 60f) }
            capture("hands-$language-${if (measured) "gauge" else "no-gauge"}-${(scale * 100).toInt()}.png")
        }
    }

    private fun anyText(text: String) = SemanticsMatcher("says $text") { node ->
        (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).any { text in it }
    }

    private fun capture(name: String) {
        val file = java.io.File("../../build/review/session-hands/$name").canonicalFile
        file.parentFile?.mkdirs()
        file.outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap()
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
