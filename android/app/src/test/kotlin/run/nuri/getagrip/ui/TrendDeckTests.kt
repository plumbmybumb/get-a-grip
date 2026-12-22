// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.
package run.nuri.getagrip.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
import run.nuri.getagrip.data.WorkoutLogEntity
import run.nuri.getagrip.engine.*
import run.nuri.getagrip.store.*
import run.nuri.getagrip.ui.history.TrendDeck
import run.nuri.getagrip.ui.history.TrendModel
import run.nuri.getagrip.ui.theme.GetAGripTheme
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/// The deck's finished model outlives the tab, for exactly as long as it is still true.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h820dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrendDeckTests {
    @get:Rule val compose = createComposeRule()
    private val db = GetAGripDatabase.inMemory(RuntimeEnvironment.getApplication())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val gateway = RoomStoreGateway(db)
    private val store = TemplateStore(gateway, DayClock(), InMemoryRoutineSettings(), RecordingAlarmScheduler(), scope)
    private val feed = HistoryFeed(gateway.asHistorySource(), scope, processingDispatcher = Dispatchers.Unconfined)
    private val routine = UUID.randomUUID()
    private var names by mutableStateOf(mapOf(routine to "Morning"))
    private var isShown by mutableStateOf(true)

    @After fun close() { scope.cancel(); db.close() }

    private val kept: TrendModel? get() = feed.trends(feed.logs, names)
    private val TrendModel.sessions: Int get() = routines.sumOf { card -> card.series.values.sumOf { it.size } }

    private fun log(day: Int): WorkoutLogEntity {
        val start = Instant.parse("2026-01-01T08:00:00Z").plusSeconds(day * 86_400L)
        val reps = (0 until 6).map {
            RepSummary(repIndex = it, grip = GripSpec(), heldSeconds = 10.0, peakKg = 22.0, avgKg = 20.0 + day % 5)
        }
        return WorkoutLogEntity.from(SessionPlan(name = "Morning"), routine, "Morning", 2, reps,
            start, start.plusSeconds(600), DayStamp.trainingDayOf(start))
    }

    private fun show(days: Int) {
        val logs = (1..days).map(::log)
        read { logs.forEach { db.logs().upsert(it) } }
        compose.setContent { GetAGripTheme(darkTheme = false) { if (isShown) TrendDeck(feed, names) } }
    }

    /// Written, then read again, as the History screen does it.
    private fun read(write: suspend () -> Unit) {
        val before = feed.logs
        compose.runOnIdle { runBlocking { write() }; feed.refresh() }
        settle { feed.logs !== before }
    }

    /// Room answers through the real main looper, which Compose's own waiting never runs.
    private fun settle(condition: () -> Boolean) = compose.waitUntil(5_000) { compose.runOnIdle(condition) }

    private fun built(): TrendModel {
        settle { kept != null }
        return assertNotNull(kept)
    }

    private fun leaveAndComeBack() {
        compose.runOnIdle { isShown = false }
        compose.waitForIdle()
        compose.runOnIdle { isShown = true }
        compose.waitForIdle()
    }

    @Test fun comingBackToHistoryBuildsNothing() {
        show(days = 3)
        val first = built()
        compose.runOnIdle { isShown = false }
        compose.waitForIdle()
        // Frame by frame: the card is there with the tab, never the placeholder first.
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { isShown = true }
        repeat(3) {
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithContentDescription("Load per grip").assertDoesNotExist()
        }
        compose.onNodeWithText("Morning").assertIsDisplayed()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertSame(first, kept)
    }

    @Test fun aWorkoutRecordedDeletedAndBroughtBackIsInTheTrendOrNot() {
        show(days = 3)
        assertEquals(3, built().sessions)
        val fourth = log(4)
        read { store.recordSession(SessionPlan(name = "Morning"), LogIdentity(fourth.id, routine, "Morning", 2),
            fourth.reps, fourth.startedAt, fourth.finishedAt, null) }
        assertEquals(4, built().sessions)
        leaveAndComeBack()
        assertEquals(4, built().sessions)
        read { store.deleteSession(feed.logs.first()) }
        assertEquals(3, built().sessions)
        read { store.undoDeleteSession() }
        assertEquals(4, built().sessions)
    }

    @Test fun aReadHistoryForgetsTheModelBeforeAnybodyCanAskForIt() {
        show(days = 3)
        built()
        compose.runOnIdle { isShown = false }
        compose.waitForIdle()
        read { db.logs().upsert(log(4)) }
        assertNull(kept, "nothing was there to build it again")
    }

    @Test fun aRenamedRoutineIsBuiltAgainUnderItsNewName() {
        show(days = 3)
        val old = names
        val first = built()
        compose.runOnIdle { names = mapOf(routine to "Evening") }
        settle { kept != null }
        assertNotSame(first, kept)
        compose.onNodeWithText("Evening").assertIsDisplayed()
        compose.onNodeWithText("Morning").assertDoesNotExist()
        assertNull(feed.trends(feed.logs, old))
    }

    /// Leaving in the middle of a build stops it, and a stopped build ends with an empty model.
    @Test fun aBuildLeftInTheMiddleIsNeverKept() {
        isShown = false
        show(days = 3)
        val reached = CountDownLatch(1)
        val leftAgain = CountDownLatch(1)
        val renamed = mapOf(routine to "Evening")
        names = object : Map<UUID, String> by renamed {
            /// The build asks this of its first workout, and waits here until nobody looks.
            override fun containsKey(key: UUID): Boolean {
                reached.countDown()
                leftAgain.await(5, TimeUnit.SECONDS)
                return renamed.containsKey(key)
            }
        }
        compose.runOnIdle { isShown = true }
        settle { reached.count == 0L }
        compose.runOnIdle { isShown = false }
        compose.waitForIdle()
        assertNull(kept)
        leftAgain.countDown()
        Thread.sleep(200)
        compose.runOnIdle { assertNull(kept, "${kept?.sessions} sessions of 3") }

        compose.runOnIdle { isShown = true }
        assertEquals(3, built().sessions)
    }

    /// Every workout under a name of its own: a card each, and only the near ones are made.
    @Test fun thousandsOfNamesComposeAHandfulOfCards() {
        val logs = (1..3_000).map { log(it).copy(templateID = null, templateName = "Name $it") }
        val model = TrendModel.build(logs.reversed(), emptyMap())
        assertEquals(TrendModel.MAX_GRIPS, model.routines.size)
        assertEquals("Name 3000", model.routines.first().name)
        feed.keepTrends(feed.logs, names, model)
        compose.setContent { GetAGripTheme(darkTheme = false) { TrendDeck(feed, names) } }
        compose.onNodeWithText("Name 3000").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Name ", substring = true).fetchSemanticsNodes().size < 20)
        compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("Name 3000"))).performScrollToIndex(999)
        compose.onNodeWithText("Name 2001").assertIsDisplayed()
    }

    @Test fun thousandsOfGripsInOneRoutineMakeAHandfulOfChips() {
        val pulls = (1..5_000).map { RepSummary(grip = GripSpec(10 + it), heldSeconds = 10.0, peakKg = 22.0, avgKg = 20.0) }
        val model = TrendModel.build(listOf(log(1)), names, reps = { pulls })
        assertEquals(TrendModel.MAX_GRIPS, model.routines.single().grips.size)
        feed.keepTrends(feed.logs, names, model)
        compose.setContent { GetAGripTheme(darkTheme = false) { TrendDeck(feed, names) } }
        compose.onNodeWithText("Morning").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("mm", substring = true).fetchSemanticsNodes().size < 40)
    }
}
