// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import run.nuri.getagrip.engine.FingerSet
import run.nuri.getagrip.engine.GripPosition
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.ui.builder.GripPanel
import run.nuri.getagrip.ui.builder.GripToken
import run.nuri.getagrip.ui.components.EdgeMark
import run.nuri.getagrip.ui.components.FingerGlyph
import run.nuri.getagrip.ui.components.HandMark
import run.nuri.getagrip.ui.components.PalmHand
import run.nuri.getagrip.ui.components.PositionChipRow
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.LocalGripPalette
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/// Naming an exercise where a grip is chosen: the choice in the heading, its name field, and
/// what goes away with the fingers.
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h820dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CustomExercisePickerTests {
    @get:Rule val compose = createComposeRule()
    private val crimp = GripSpec(15, FingerSet.frontTwo, GripPosition.openHand)
    private var grip by mutableStateOf(crimp)
    private var closed = false

    @After fun close() { L10n.lookup = null }

    private fun exercise(name: String) = GripSpec(position = GripPosition.exercise(name)!!)
    private fun tr(text: String) = RuntimeEnvironment.getApplication().tr(text)

    private fun show(dark: Boolean = false, fontScale: Float = 1f, content: @Composable () -> Unit) {
        val context: Context = RuntimeEnvironment.getApplication()
        L10n.lookup = { context.tr(it) }
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                GetAGripTheme(darkTheme = dark) {
                    Box(Modifier.fillMaxSize().background(LocalGripPalette.current.field)) { content() }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun showPanel(dark: Boolean = false, fontScale: Float = 1f, exercises: List<String> = emptyList()) =
        show(dark, fontScale) {
            GripPanel(grip, exercises.map { exercise(it).position }, onChange = { grip = it }, onClose = { closed = true })
        }

    private fun chip(name: String) = compose.onNode(hasText(name) and hasClickAction())
    private fun other() = NameFieldDriver(compose, compose.onNodeWithTag("grip.other").fetchSemanticsNode())

    /// Names one the way a person does, and waits for the screen behind.
    private fun name(exercise: String) = other().run { type(exercise); tap(tr("Save")); waitUntilClosed() }

    private fun capture(name: String, image: Bitmap = compose.onRoot().captureToImage().asAndroidBitmap()) {
        val file = File("../../build/review/exercise/$name.png").canonicalFile
        file.parentFile?.mkdirs()
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun theGripChangesOnlyOnceThereIsAName() {
        showPanel()
        capture("panel-finger-grip")
        other().run {
            assertFalse(canTap("Save"))
            // Spaces and a direction mark leave nothing behind, so there is still no name.
            type("  \u200E ")
            assertFalse(canTap("Save"))
            pressDone()
            assertTrue(isOpen)
            assertEquals(crimp, grip)
            type("Wrist   flexion ")
            assertTrue(canTap("Save"))
            assertEquals(crimp, grip, "nothing is chosen while typing")
            capture("name", image())
            tap("Save")
            waitUntilClosed()
        }
        assertEquals("20||~Wrist flexion", grip.key)
        chip("Wrist flexion").assertIsSelected()
        capture("panel-exercise")
    }

    @Test fun cancelLeavesTheGripAlone() {
        showPanel()
        other().run { type("Wrist flexion"); tap("Cancel"); waitUntilClosed() }
        assertEquals(crimp, grip)
        other().run {
            assertEquals("", text())
            assertFalse(canTap("Save"))
            tap("Cancel")
            waitUntilClosed()
        }
    }

    /// An exercise has no edge and no fingers. Leaving one brings back the ones there were, and
    /// its name stays on offer.
    @Test fun leavingAnExerciseBringsTheEdgeAndFingersBack() {
        showPanel(exercises = listOf("Biceps curl"))
        val edge = compose.onNode(hasContentDescription("Edge") and hasAnyAncestor(hasTestTag("grip.panel")))
        val index = compose.onNode(hasContentDescription("Index finger", substring = true))
        edge.assertExists()
        index.assertExists()
        other().run { type("Wrist flexion"); pressDone(); waitUntilClosed() }
        assertEquals("Wrist flexion", grip.displayName)
        edge.assertDoesNotExist()
        index.assertDoesNotExist()
        compose.onNodeWithText("20 mm", substring = true).assertDoesNotExist()

        chip("Biceps curl").performClick()
        assertEquals("20||~Biceps curl", grip.key)
        chip("Wrist flexion").assertExists()
        chip("Half crimp").performClick()
        assertEquals(GripSpec(15, FingerSet.frontTwo, GripPosition.halfCrimp), grip)
        edge.assertExists()
        index.assertExists()
        chip("Wrist flexion").assertExists()
    }

    /// The six grips fill two rows, and only a name somebody gave adds a third.
    @Test fun theChoiceStandsInTheHeadingAndTheGripsFillTwoRows() {
        showPanel()
        fun top(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().boundsInRoot
        fun rows() = (GripPosition.known.map { it.name } + "Wrist flexion").flatMap { name ->
            compose.onAllNodes(hasText(name) and hasClickAction()).fetchSemanticsNodes().map { it.boundsInRoot.top }
        }.toSet().size
        val other = top(compose.onNodeWithTag("grip.other"))
        val heading = top(compose.onNodeWithText(tr("GRIP")))
        assertTrue(heading.center.y in other.top..other.bottom && other.left >= heading.right, "$heading, $other")
        assertEquals(2, rows())

        // The first row begins where the choice ends, so its top edge is still its own.
        val chips = GripPosition.known.take(3).map { chip(it.name) }
        for (chip in chips) {
            assertTrue(top(chip).top >= other.bottom, "${top(chip)} under $other")
            chip.performTouchInput { click(Offset(width - 12f, 1f)) }
            chip.assertIsSelected()
        }
        assertEquals(GripPosition.known[2], grip.position)
        assertEquals(null, ShadowDialog.getLatestDialog())

        name("Wrist flexion")
        assertEquals(3, rows())
    }

    /// Turning the phone over keeps the fingers to go back to and the name just given.
    @Test fun rotationKeepsTheNameAndTheFingersToGoBackTo() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            GetAGripTheme { PositionChipRow("GRIP", grip, emptyList()) { grip = it } }
        }
        name("Wrist flexion")
        assertEquals("Wrist flexion", grip.displayName)
        restoration.emulateSavedInstanceStateRestore()
        chip("Open").performClick()
        assertEquals(crimp, grip)
        chip("Wrist flexion").assertExists()
    }

    /// Twelve names at the largest text make the card taller than the screen. Done stays in
    /// reach, and every name is whole.
    @Test @Config(qualifiers = "fr-w360dp-h640dp-xhdpi")
    fun everyNameFitsAndDoneIsInReachAtTheLargestText() {
        val names = listOf("Flexion du poignet avec un halte", "Rotation externe épaule élastiqu") +
            (1..10).map { "Exercice $it" }
        grip = exercise(names.first())
        showPanel(fontScale = 2f, exercises = names)
        capture("panel-french-largest-1")
        for (name in names + tr("Other exercise…")) chip(name).performScrollTo().assertIsDisplayed()
        compose.assertWordsFit("grip.panel")
        compose.onNodeWithText(tr("Done")).performScrollTo().assertIsDisplayed()
        capture("panel-french-largest-2")
        compose.onNodeWithText(tr("Done")).performClick()
        assertTrue(closed)
    }

    @Test @Config(qualifiers = "fr-w360dp-h740dp-night-xhdpi") fun panelFrenchDark() {
        showPanel(dark = true, exercises = listOf("Flexion du poignet", "Curl biceps"))
        chip("Flexion du poignet").performClick()
        compose.waitForIdle()
        compose.assertWordsFit("grip.panel")
        capture("panel-french-dark")
        other().run { type("Flexion des doigts"); capture("name-french-dark", image()); tap("Annuler"); waitUntilClosed() }
    }

    /// The panel is dark whatever the window is, and the name field is a window of its own.
    @Test fun theNameFieldIsDrawnForTheWindowNotThePanel() {
        showPanel()
        other().run {
            val image = image()
            // Beside the title, inside the dialog: a light window gets a light one.
            val surface = Color(image.getPixel(image.width / 2, image.height / 2))
            assertTrue(surface.alpha == 1f && surface.red > 0.8f, "$surface")
            tap("Cancel")
            waitUntilClosed()
        }
    }

    /// Every drawing of a hand has one plain block for an exercise, in the hand's own place.
    @Test fun everyMarkIsOnePlainBlock() {
        val wrist = exercise("Wrist flexion")
        show {
            Column(Modifier.fillMaxWidth().padding(24.dp).verticalScroll(rememberScrollState())) {
                for (grip in listOf(GripSpec(), wrist)) {
                    val name = if (grip == wrist) "exercise" else "hand"
                    GripToken(grip) {}
                    Box(Modifier.testTag("glyph.$name")) { FingerGlyph(grip.fingers, dot = 14.dp, gap = 6.dp) }
                    Box(Modifier.testTag("edge.$name")) { EdgeMark(grip.fingers, barWidth = 10.dp) }
                    Box(Modifier.testTag("mark.$name")) { HandMark(grip.fingers, barWidth = 10.dp) }
                }
                PalmHand(grip = wrist, side = Side.left)
            }
        }
        for (mark in listOf("glyph", "edge", "mark")) {
            val hand = compose.onNodeWithTag("$mark.hand").fetchSemanticsNode().size
            assertEquals(hand, compose.onNodeWithTag("$mark.exercise").fetchSemanticsNode().size, mark)
            // Solid right across: four bars leave gaps along any line through them.
            val image = compose.onNodeWithTag("$mark.exercise").captureToImage().asAndroidBitmap()
            val y = image.height / 3
            assertEquals(1, (4 until image.width - 4).map { image.getPixel(it, y) }.toSet().size, "$mark is one block")
        }
        compose.onNodeWithText("Wrist flexion").assertExists()
        capture("marks")
    }
}
