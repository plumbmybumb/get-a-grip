// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import run.nuri.getagrip.engine.HandMode
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.engine.RunnerEvent
import run.nuri.getagrip.engine.RunnerPhase
import run.nuri.getagrip.store.LocalDeviceStore
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.runner.RunnerLive
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.units.WeightUnit
import run.nuri.getagrip.ui.units.WeightUnits
import kotlin.test.assertTrue

/// Every moment of a session on the smallest phones and at every text size: no word cut or broken,
/// the seconds in sight without scrolling, the dock whole, and without a gauge the ring clear of
/// what stands above and under it.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RunnerFitTests {
    @get:Rule val compose = createComposeRule()
    private var originalUnits = WeightUnit.kg
    private var run by mutableStateOf<TwoHandsSession?>(null)
    private var fontScale by mutableFloatStateOf(1f)

    @Before fun usePredictableUnits() { originalUnits = WeightUnits.current; WeightUnits.current = WeightUnit.kg }
    @After fun restoreState() { WeightUnits.current = originalUnits; L10n.lookup = null }

    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi") fun small() = everyMoment(timerOnly = false)
    @Test @Config(qualifiers = "fr-w360dp-h640dp-xhdpi") fun smallFrench() = everyMoment(timerOnly = false)
    @Test @Config(qualifiers = "fr-w360dp-h740dp-xhdpi") fun tallerFrench() = everyMoment(timerOnly = false)
    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi") fun smallNoGauge() = everyMoment(timerOnly = true)
    @Test @Config(qualifiers = "fr-w360dp-h640dp-xhdpi") fun smallNoGaugeFrench() = everyMoment(timerOnly = true)
    @Test @Config(qualifiers = "fr-w360dp-h740dp-xhdpi") fun tallerNoGaugeFrench() = everyMoment(timerOnly = true)

    private fun everyMoment(timerOnly: Boolean) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        L10n.lookup = { context.tr(it) }
        compose.setContent {
            val density = LocalDensity.current
            run?.let { h ->
                key(h) {
                    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale), LocalDeviceStore provides h.device) {
                        GetAGripTheme(darkTheme = false) {
                            Box(Modifier.fillMaxSize().background(LocalGripPalette.current.field).testTag("screen")) {
                                RunnerLive(h.session, timerOnly)
                            }
                        }
                    }
                }
            }
        }
        for (hands in listOf(HandMode.alternateEachRep, HandMode.alternateRounds)) {
            TwoHandsSession(hands, timerOnly = timerOnly).use { h ->
                fun until(arrived: () -> Boolean) = repeat(2_000) { if (!arrived()) if (timerOnly) h.tick(0.1) else h.sample(0.0) }
                compose.runOnIdle { run = h; h.tick(0.5) }
                if (!timerOnly) fits(h, "$hands no reading yet")
                compose.runOnIdle { if (timerOnly) h.tick(1.0) else h.advance(1.0, 0.0) }
                fits(h, "$hands lead-in")
                compose.runOnIdle {
                    until { h.session.snapshot.phase.let { it is RunnerPhase.Armed || it is RunnerPhase.Working } }
                    if (timerOnly) h.tick(2.0) else h.advance(2.0, 13.3)
                }
                fits(h, "$hands pull")
                if (!timerOnly) {
                    compose.runOnIdle { h.pullOut() }
                    fits(h, "$hands let go")
                }
                compose.runOnIdle { until { h.session.snapshot.phase is RunnerPhase.Resting } }
                fits(h, "$hands rest")
                compose.runOnIdle { h.session.send(RunnerEvent.Pause) }
                fits(h, "$hands paused")
                compose.runOnIdle {
                    h.session.send(RunnerEvent.Resume)
                    if (timerOnly) until { h.session.snapshot.isSetBreak } else h.finishSet()
                }
                fits(h, "$hands set break")
                if (!timerOnly) {
                    compose.runOnIdle { h.client.disconnect() }
                    fits(h, "$hands gauge lost")
                }
                compose.runOnIdle { run = null }
            }
        }
    }

    private fun fits(h: TwoHandsSession, moment: String) = listOf(1f, 1.15f, 1.3f, 1.5f, 2f).forEach { size ->
        val at = "$moment at $size"
        compose.runOnIdle { fontScale = size }
        compose.waitForIdle()
        try { compose.assertWordsFit("screen") } catch (e: AssertionError) { throw AssertionError("$at: ${e.message}", e) }
        fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        val dock = bounds("runner.dock")
        val screen = compose.onRoot().fetchSemanticsNode().size
        assertTrue(dock.boundsInRoot.height >= dock.size.height - 1 && dock.boundsInRoot.bottom <= screen.height, "$at: the dock is cut")
        val seconds = compose.onAllNodes(hasText("${h.session.snapshot.secondsShown}") and hasAnyAncestor(hasTestTag("screen")),
            useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue(seconds.any { it.size.height > 0 && it.boundsInRoot.height >= it.size.height - 1 &&
            it.boundsInRoot.bottom <= dock.boundsInRoot.top }, "$at: the seconds are out of sight")
        if (!h.session.timerOnly) return@forEach
        val dial = bounds("runner.timerDial").let { it.positionInRoot.y..it.positionInRoot.y + it.size.height }
        assertTrue(seconds.any { it.positionInRoot.y >= dial.start && it.positionInRoot.y + it.size.height <= dial.endInclusive },
            "$at: the number is taller than its ring's room")
        assertTrue(dial.endInclusive - dial.start >= 120 * 2, "$at: no room for the ring")
    }
}
