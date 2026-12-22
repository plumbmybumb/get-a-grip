// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.data.SessionTemplateEntity
import run.nuri.getagrip.engine.*
import run.nuri.getagrip.store.*
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.maxes.NewMaxDraft
import run.nuri.getagrip.ui.maxes.NewMaxSheet
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.LocalGripPalette
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/// New max keeps its two ways to record in a bar at the bottom: neither hides under the fold,
/// and neither covers the last grip.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NewMaxActionsTests {
    @get:Rule val compose = createComposeRule()

    private val db = GetAGripDatabase.inMemory(RuntimeEnvironment.getApplication())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = TemplateStore(RoomStoreGateway(db), DayClock(), InMemoryRoutineSettings(), RecordingAlarmScheduler(), scope)

    @After fun close() { L10n.lookup = null; scope.cancel(); db.close() }

    private lateinit var view: View

    private fun show(routine: Boolean = true, dark: Boolean = false, fontScale: Float = 1f, onEnter: (GripSpec) -> Unit = {}) {
        if (routine) runBlocking {
            db.routines().upsert(SessionTemplateEntity.from(RoutineDraft.starter.normalized, 0))
            store.syncDerived()
        }
        val context: Context = RuntimeEnvironment.getApplication()
        L10n.lookup = { context.tr(it) }
        val draft = NewMaxDraft()
        compose.setContent {
            view = LocalView.current
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale), LocalTemplateStore provides store) {
                GetAGripTheme(darkTheme = dark) {
                    Box(Modifier.fillMaxSize().background(LocalGripPalette.current.field)) {
                        NewMaxSheet(draft, onMeasure = { _, _, _ -> }, onEnter = onEnter, onShared = {}, onClose = {})
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val file = File("../../build/review/new-max/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    /// Both buttons are on screen as it opens, wholly, and the last chip still scrolls clear of them.
    private fun checkTheBar(name: String) {
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val measure = compose.onNodeWithTag("newMax.measure").assertIsDisplayed().fetchSemanticsNode()
        val enter = compose.onNodeWithTag("newMax.enter").assertIsDisplayed().fetchSemanticsNode()
        for (button in listOf(measure, enter)) {
            assertEquals(button.size.height.toFloat(), button.boundsInRoot.height, "a button is cut off")
            assertTrue(button.boundsInRoot.bottom <= screen.bottom)
        }
        capture(name)
        val chip = compose.onNodeWithText(RuntimeEnvironment.getApplication().tr("Finger curl")).performScrollTo().assertIsDisplayed()
        assertTrue(chip.fetchSemanticsNode().boundsInRoot.bottom <= minOf(measure.boundsInRoot.top, enter.boundsInRoot.top),
            "the bar covers the last grip")
        capture("$name-end")
        assertEquals(measure.boundsInRoot, compose.onNodeWithTag("newMax.measure").fetchSemanticsNode().boundsInRoot,
            "the bar scrolls away")
    }

    @Test fun theTwoWaysToRecordStayAtTheBottom() {
        var entered = 0
        show { entered++ }
        checkTheBar("bar")
        compose.onNodeWithTag("newMax.enter").performClick()
        compose.runOnIdle { assertEquals(1, entered) }
        compose.onNodeWithTag("newMax.measure").performClick()
        compose.onNodeWithTag("max.mode.hands").assertIsDisplayed()
    }

    /// Before the first routine there is nothing to offer from one: no heading, no row.
    @Test fun withoutARoutineNoGripIsOfferedFromOne() {
        show(routine = false)
        compose.onNodeWithText("FROM YOUR ROUTINES").assertDoesNotExist()
        compose.onNodeWithTag("newMax.recentGrips").assertDoesNotExist()
        compose.onNodeWithText(GripSpec().displayName).assertIsDisplayed()
        checkTheBar("no-routine")
    }

    @Config(sdk = [35], qualifiers = "fr-w411dp-h891dp-xhdpi")
    @Test fun withoutARoutineInFrenchInTheDark() {
        show(routine = false, dark = true)
        compose.onNodeWithText("DE TES ROUTINES").assertDoesNotExist()
        checkTheBar("no-routine-french-dark")
    }

    /// Typing an edge covers the bar instead of lifting it over the fields.
    @Test fun theKeyboardCoversTheBar() {
        show()
        val before = compose.onNodeWithTag("newMax.measure").fetchSemanticsNode().boundsInRoot
        val keyboard = 600
        compose.runOnIdle {
            view.dispatchApplyWindowInsets(assertNotNull(WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard)).build().toWindowInsets()))
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(before, compose.onNodeWithTag("newMax.measure").fetchSemanticsNode().boundsInRoot)
        val chip = compose.onNodeWithText("Finger curl").performScrollTo().fetchSemanticsNode().boundsInRoot
        assertTrue(chip.bottom <= compose.onRoot().fetchSemanticsNode().boundsInRoot.bottom - keyboard, "$chip")
    }

    @Test fun theBarHoldsAtTheLargestText() {
        show(fontScale = 2f)
        checkTheBar("bar-largest")
    }

    @Config(sdk = [35], qualifiers = "fr-w411dp-h891dp-xhdpi")
    @Test fun theBarInFrenchInTheDark() {
        show(dark = true)
        checkTheBar("bar-french-dark")
    }

    @Config(sdk = [35], qualifiers = "fr-w360dp-h740dp-xhdpi")
    @Test fun theBarInFrenchAtTheLargestText() {
        show(fontScale = 2f)
        checkTheBar("bar-french-largest")
    }

    /// Sideways and on a tablet the two stand side by side, which leaves the grip its room.
    @Config(sdk = [35], qualifiers = "w740dp-h360dp-land-xhdpi")
    @Test fun theBarSideways() {
        show()
        checkTheBar("bar-sideways")
        assertEquals(compose.onNodeWithTag("newMax.measure").fetchSemanticsNode().boundsInRoot.top,
            compose.onNodeWithTag("newMax.enter").fetchSemanticsNode().boundsInRoot.top)
    }

    @Config(sdk = [35], qualifiers = "w820dp-h1180dp-mdpi")
    @Test fun theBarOnATablet() {
        show()
        checkTheBar("bar-tablet")
    }
}
