// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.content.Intent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import run.nuri.getagrip.FakeClock
import run.nuri.getagrip.GetAGripApplication
import run.nuri.getagrip.MainActivity
import run.nuri.getagrip.RecordingProgressorClient
import run.nuri.getagrip.ble.ProgressorConnectionState
import run.nuri.getagrip.engine.ForceSample
import run.nuri.getagrip.engine.PlanMath
import run.nuri.getagrip.engine.ProgressorEvent
import run.nuri.getagrip.engine.RunnerPhase
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.runner.RunnerSession
import run.nuri.getagrip.runner.WorkoutViewModel
import run.nuri.getagrip.store.DeviceStore
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.units.WeightUnit
import run.nuri.getagrip.ui.units.WeightUnits
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/// An exercise from its name to its place in History, in the real app: named for a new max,
/// offered in the builder, given a percentage of that max, pulled, saved and read back.
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h820dp-notnight-xhdpi", application = GetAGripApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CustomExerciseFlowTests {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var application: GetAGripApplication
    private lateinit var controller: ActivityController<MainActivity>
    private val clock = FakeClock()
    private val client = RecordingProgressorClient()
    private var micros = 0u
    private val units = WeightUnits.current

    @Before fun launchActualApp() {
        application = ApplicationProvider.getApplicationContext()
        compose.runOnUiThread {
            val intent = Intent(application, MainActivity::class.java).putExtra("mockDevice", true)
            controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup().visible()
        }
        compose.waitForIdle()
        WeightUnits.current = WeightUnit.kg
    }

    @After fun closeActualApp() {
        WeightUnits.current = units
        if (::controller.isInitialized) compose.runOnUiThread { controller.pause().stop().destroy() }
        application.gaugeScope.cancel()
        application.storeScope.cancel()
        application.database.close()
    }

    /// Room answers through the real main looper — see `ProfileSwitchTests`.
    private fun settle(condition: () -> Boolean) {
        compose.waitUntil(5_000) { compose.runOnIdle(condition) }
        compose.waitForIdle()
    }

    private fun tap(text: String) = compose.onNode(hasText(text) and hasClickAction()).performClick()

    private fun capture(name: String) {
        compose.waitForIdle()
        val file = File("../../build/review/exercise/$name.png").canonicalFile
        file.parentFile?.mkdirs()
        val image = compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap()
        file.outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun sample(session: RunnerSession, kg: Double) {
        clock.uptime += 0.05
        clock.wall += 0.05
        session.tickNow()
        micros += 50_000u
        client.emit(ProgressorEvent.Sample(ForceSample(kg, micros)))
    }

    @Test fun namedMeasuredTargetedPulledAndReadBack() = walk("Wrist flexion", "flow")

    /// As long a name as there can be, on a narrow phone.
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi")
    fun theLongestNameWalksTheSamePath() = walk("Flexion du poignet avec un halte", "flow-long")

    /// The third place a grip is built. There is no routine and no max yet, so nothing is offered.
    @Test @Config(qualifiers = "fr-w360dp-h740dp-night-xhdpi")
    fun aCriticalForceTestTakesANameToo() {
        fun tr(text: String) = application.tr(text)
        tap(tr("Benchmarks"))
        compose.onNodeWithTag("maxes.add").performClick()
        compose.onNodeWithTag("maxes.add.criticalForce").performClick()
        compose.onNodeWithTag("cf.grip").performScrollTo().performClick()
        compose.onNodeWithText(tr("FINGERS")).assertExists()
        NameFieldDriver(compose, compose.onNodeWithTag("grip.other").performScrollTo().fetchSemanticsNode()).run {
            type("Flexion du poignet")
            pressDone()
            waitUntilClosed()
        }
        compose.onNodeWithText(tr("FINGERS")).assertDoesNotExist()
        compose.onNodeWithContentDescription(tr("Edge")).assertDoesNotExist()
        compose.onNode(hasText("Flexion du poignet") and isSelected()).assertExists()
        compose.onNode(hasText("Flexion du poignet") and hasTestTag("cf.grip")).assertExists()
        capture("critical-force-french-dark")
    }

    private fun walk(name: String, images: String) {
        val templates = application.templates
        val key = "20||~$name"

        // Name it for a new max. Its edge and fingers leave the screen with the finger grip.
        tap("Benchmarks")
        compose.onNodeWithTag("maxes.add").performClick()
        compose.onNodeWithTag("maxes.add.max").performClick()
        compose.onNodeWithText("FINGERS").assertExists()
        NameFieldDriver(compose, compose.onNodeWithTag("grip.other").performScrollTo().fetchSemanticsNode()).run {
            type("  ${name.replaceFirst(" ", "   ")} ")
            tap("Save")
            waitUntilClosed()
        }
        compose.onNodeWithText("FINGERS").assertDoesNotExist()
        compose.onNodeWithContentDescription("Edge").assertDoesNotExist()
        compose.onNode(hasText(name) and hasClickAction()).assertIsSelected()
        capture("$images-1-new-max")
        compose.onNodeWithTag("newMax.enter").performClick()
        for ((side, kg) in listOf("Left" to "20", "Right" to "16")) {
            compose.onNodeWithContentDescription("$side hand, 0.0 kg. Double tap to type a value.").performScrollTo().performClick()
            compose.onNode(hasSetTextAction()).performTextInput(kg)
            compose.onNode(hasSetTextAction()).performImeAction()
        }
        capture("$images-2-max")
        compose.onNodeWithTag("maxEdit.save").performClick()
        settle { templates.currentMaxes.size == 2 }
        assertEquals(20.0, templates.maxTable.exact(key, Side.left))
        settle { compose.onAllNodesWithTag("maxes.card.$key").fetchSemanticsNodes().isNotEmpty() }
        capture("$images-3-benchmarks")

        // A routine of it: the builder already offers the name, and a set takes 80 to 100 %.
        tap("Today")
        tap("Build my routine")
        compose.onNodeWithContentDescription("Target load", substring = true).performScrollTo().performClick()
        tap("% of max")
        compose.onNodeWithText("80–100 %").performScrollTo().performClick()
        tap("Next")
        tap("Add a set")
        compose.onNodeWithContentDescription("Grip").performScrollTo().performClick()
        compose.onNode(hasText(name) and hasClickAction() and hasAnyAncestor(hasTestTag("grip.panel")))
            .performScrollTo().performClick().assertIsSelected()
        capture("$images-4-panel")
        compose.onNodeWithText("Done").performScrollTo().performClick()
        compose.onNode(hasContentDescription("Grip") and hasStateDescription(name)).assertExists()
        capture("$images-5-set")
        tap("Next")
        tap("Save routine")
        settle { templates.routines.isNotEmpty() }
        val routine = templates.routines.single()
        assertEquals(listOf(key), routine.plan.sets.map { it.grip.key })
        val slots = PlanMath.sequence(routine.plan, templates.maxTable)
        assertEquals(16.0..20.0, slots.first { it.side == Side.left }.targetBand)
        assertEquals(13.0..16.0, slots.first { it.side == Side.right }.targetBand)
        compose.onNodeWithText("20 mm", substring = true).assertDoesNotExist()
        capture("$images-6-today")

        // Every pull of it, on a gauge that reads what the target asks for.
        lateinit var model: WorkoutViewModel
        compose.runOnIdle {
            model = ViewModelProvider(controller.get())[WorkoutViewModel::class.java]
            assertTrue(model.start(routine, application.profiles.own.sessionDrafts) { scope ->
                client.setState(ProgressorConnectionState.Connected)
                RunnerSession(plan = routine.plan, routineName = routine.name, maxes = templates.maxTable,
                    device = DeviceStore(client, scope = scope, clock = clock), scope = scope, clock = clock)
            })
        }
        val session = assertNotNull(model.active).session
        fun pull(until: () -> Boolean) = compose.runOnIdle {
            repeat(20_000) {
                if (until()) return@runOnIdle
                val snapshot = session.snapshot
                val band = snapshot.targetBand
                val holds = snapshot.phase is RunnerPhase.Armed || snapshot.phase is RunnerPhase.Working
                sample(session, if (holds && band != null) (band.start + band.endInclusive) / 2 else 0.0)
            }
            error("still ${session.snapshot.phase}")
        }
        pull { (session.runner.heldSeconds) > 1 }
        compose.onNodeWithText(name).assertIsDisplayed()
        pull { session.snapshot.phase is RunnerPhase.Resting }
        compose.onNodeWithTag("runner.restFocus.grip", useUnmergedTree = true).assertTextEquals(name)
        pull { session.snapshot.isFinished }
        settle { compose.onAllNodesWithText("Save and finish").fetchSemanticsNodes().isNotEmpty() }
        capture("$images-7-summary")
        compose.onNodeWithText("Save and finish").performClick()
        settle { model.active == null }
        val log = runBlocking { application.database.logs().all() }.single()
        assertEquals(setOf(key), log.reps.map { it.grip.key }.toSet())
        assertEquals(slots.size, log.reps.size)

        // Read back.
        tap("History")
        settle { compose.onAllNodesWithText(name, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        capture("$images-8-history")
        compose.onNode(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .performScrollToNode(hasTestTag("history.session"))
        compose.onNodeWithTag("history.session").performClick()
        // Put together off the main thread, and not drawn until it is.
        settle { compose.onAllNodesWithTag("sessionDetail.export").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText(name, useUnmergedTree = true).onFirst().assertExists()
        capture("$images-9-session")
        compose.runOnUiThread { controller.get().onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        tap("Benchmarks")
        settle { compose.onAllNodesWithTag("maxes.card.$key").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("maxes.card.$key").performScrollTo().performClick()
        capture("$images-10-benchmarks")
    }
}
