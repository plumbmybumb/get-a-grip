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
import org.robolectric.shadows.ShadowSystemClock
import run.nuri.getagrip.GetAGripApplication
import run.nuri.getagrip.MainActivity
import run.nuri.getagrip.data.SessionTemplateEntity
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.HandMode
import run.nuri.getagrip.engine.RoutineDraft
import run.nuri.getagrip.engine.RunnerEvent
import run.nuri.getagrip.engine.SessionKind
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.runner.WorkoutViewModel
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Exercise the real routes: a card-only callback test cannot distinguish an
 * overview from accidentally opening the builder or switching tabs under a sheet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h820dp-notnight-mdpi", application = GetAGripApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoutineOverviewNavigationTests {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var application: GetAGripApplication
    private lateinit var controller: ActivityController<MainActivity>
    private lateinit var template: SessionTemplateEntity

    @Before fun launchActualApp() {
        application = ApplicationProvider.getApplicationContext()
        val plan = SessionPlan(
            name = "Precision routine",
            sets = listOf(
                SetPlan(grip = GripSpec(edgeMM = 20), repsPerSide = 3),
                SetPlan(grip = GripSpec(edgeMM = 15), repsPerSide = 2),
            ),
            handMode = HandMode.alternateEachRep,
            holdSeconds = 7,
            restSeconds = 13,
            setBreakSeconds = 45,
            leadInSeconds = 5,
        )
        template = SessionTemplateEntity.from(RoutineDraft.blank(plan.name).copy(plan = plan), 0)
        runBlocking { application.database.routines().upsert(template) }
        compose.runOnUiThread {
            val intent = Intent(application, MainActivity::class.java).putExtra("mockDevice", true)
            controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup().visible()
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.runOnIdle { application.templates.routines.any { it.id == template.id } }
        }
        compose.onNodeWithTag("today.routineOverview").assertIsDisplayed()
    }

    @After fun closeActualApp() {
        if (::controller.isInitialized) {
            compose.runOnUiThread { controller.pause().stop().destroy() }
        }
        if (::application.isInitialized) {
            application.gaugeScope.cancel()
            application.storeScope.cancel()
            application.database.close()
        }
    }

    @Test fun planRowShowsReadOnlyOverviewBeforeOpeningTheExistingEditor() {
        compose.onNodeWithTag("today.routineOverview").performClick()
        compose.onNodeWithTag("routineOverview").assertIsDisplayed()
        compose.onNode(hasText(template.name) and hasAnyAncestor(hasTestTag("routineOverview")))
            .assertIsDisplayed()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        assertEquals(template, savedRoutine(), "Inspecting the plan must not mutate it")
        capture("android-routine-overview.png")

        compose.onNodeWithTag("routineOverview.edit").assertIsDisplayed().performClick()
        compose.onNodeWithText("Edit routine").assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasText(template.name)).assertIsDisplayed()
        compose.onNodeWithTag("routineOverview").assertDoesNotExist()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("today.routineOverview").assertIsDisplayed()
        assertEquals(template, savedRoutine(), "Opening and cancelling Edit must preserve the same routine")
    }

    @Test fun routineOptionsEditStillGoesDirectlyToTheSameSavedRoutine() {
        compose.onNodeWithContentDescription("Routine options").performClick()
        compose.onNodeWithText("Edit routine").performClick()
        compose.onNodeWithTag("routineOverview").assertDoesNotExist()
        compose.onNodeWithText("Edit routine").assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasText(template.name)).assertIsDisplayed()
            .performTextReplacement("Edited from options")
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            val persisted = compose.runOnIdle {
                application.templates.routines.any { it.id == template.id && it.name == "Edited from options" }
            }
            // The store publishes before the save coroutine finishes and dismisses
            // the editor. Wait for that real navigation too, not only its write.
            persisted && compose.onAllNodesWithTag("today.routineOverview").fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("today.routineOverview").assertIsDisplayed()
        compose.onNodeWithText("Edit routine").assertDoesNotExist()
        val saved = savedRoutine()
        assertEquals(template.id, saved.id)
        assertEquals("Edited from options", saved.name)
        assertEquals(template.plan.sets, saved.plan.sets)
    }

    @Test fun fortnightOpensHistoryWhileItsLogActionKeepsTodaySelected() {
        compose.onNodeWithTag("today.history").performScrollTo().performClick()
        tab("History").assertIsSelected()
        compose.onNodeWithTag("today.routineOverview").assertDoesNotExist()

        tab("Today").performClick()
        compose.onNodeWithContentDescription(
            "Log a climb or hangs without the gauge",
        ).performScrollTo().performClick()
        compose.onNodeWithText("Log a session").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        tab("Today").assertIsSelected()
        tab("History").assertIsNotSelected()
        compose.onNodeWithTag("today.routineOverview").assertExists()
        assertEquals(0, runBlocking { application.database.logs().all() }.size,
            "Cancelling the Log action must not create a session")
    }

    /// The day's last session, logged from the card: the tick pops once Today is back in view.
    /// A second one finds the day already done, and nothing that only redraws the card pops it.
    @Test fun theDoneTickPopsOnceForTheSessionThatFinishedTheDay() {
        val tick = compose.onNodeWithTag("today.done", useUnmergedTree = true)
        tick.assertDoesNotExist()
        logAClimb()
        val rest = 18f * application.resources.displayMetrics.density
        assertTrue(widths(tick) { compose.onNodeWithText("Save").performClick() }.max() > rest * 1.1f)
        assertEquals(rest, tick.width(), 0.5f)

        logAClimb()
        assertEquals(rest, widths(tick) { compose.onNodeWithText("Save").performClick() }.max(), 0.5f)

        assertEquals(rest, widths(tick) { tab("History").performClick(); tab("Today").performClick() }.max(), 0.5f)
        assertEquals(rest, widths(tick) { compose.runOnUiThread { controller.recreate() } }.max(), 0.5f)
    }

    /// The runner takes Today's place, so the tick waits for the card that comes back.
    @Test fun aRoutineFinishedInTheRunnerPopsItsTickBackOnToday() {
        log(SessionKind.hangManual)
        compose.onNodeWithText("Save").performClick()
        val tick = compose.onNodeWithTag("today.done", useUnmergedTree = true)
        compose.waitUntil(5_000) {
            compose.runOnIdle { application.templates.completed(application.templates.routines.first()) == 1 }
        }
        tick.assertDoesNotExist()

        compose.onNodeWithText("Start without a gauge").performClick()
        val model = ViewModelProvider(controller.get())[WorkoutViewModel::class.java]
        compose.runOnIdle {
            val session = model.active!!.session
            repeat(40) {
                if (session.snapshot.completedRepCount > 0) return@repeat
                ShadowSystemClock.advanceBy(Duration.ofMillis(500))
                session.tickNow()
            }
            assertEquals(1, session.snapshot.completedRepCount)
            session.send(RunnerEvent.Abort)
        }
        val rest = 18f * application.resources.displayMetrics.density
        assertTrue(widths(tick) { compose.onNodeWithText("Save and finish").performClick() }.max() > rest * 1.1f)
        assertEquals(null, model.active)
        assertEquals(rest, tick.width(), 0.5f)
    }

    private fun logAClimb() = log(SessionKind.climbLimit)

    private fun log(kind: SessionKind) {
        compose.onNodeWithContentDescription("Log a climb or hangs without the gauge").performScrollTo().performClick()
        compose.onNodeWithText(kind.shortName).performClick()
        compose.waitForIdle()
    }

    private fun SemanticsNodeInteraction.width(): Float = fetchSemanticsNode().boundsInRoot.width

    /// Every width the tick was drawn at while `action` played out.
    private fun widths(tick: SemanticsNodeInteraction, action: () -> Unit): Set<Float> {
        action()
        val seen = mutableSetOf<Float>()
        compose.mainClock.autoAdvance = false
        repeat(120) {
            compose.mainClock.advanceTimeByFrame()
            // The write itself runs on the store's own time.
            if (it < 20) Thread.sleep(10)
            compose.runOnIdle {}
            if (compose.onAllNodesWithTag("today.done", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
                seen += tick.width()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        return seen
    }

    private fun tab(label: String): SemanticsNodeInteraction = compose.onNode(
        hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected),
    )

    private fun savedRoutine(): SessionTemplateEntity = runBlocking {
        application.database.routines().byId(template.id)!!
    }

    private fun capture(name: String) {
        val output = java.io.File("../../build/review/routine-overview/$name").canonicalFile
        output.parentFile?.mkdirs()
        output.outputStream().use {
            compose.onNodeWithTag("routineOverview").captureToImage().asAndroidBitmap()
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
