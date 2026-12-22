// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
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
import run.nuri.getagrip.data.WorkoutLogEntity
import run.nuri.getagrip.engine.DayStamp
import run.nuri.getagrip.engine.FingerSet
import run.nuri.getagrip.engine.GripPosition
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.HandMode
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.engine.ReminderTime
import run.nuri.getagrip.engine.RoutineDraft
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.store.DayClock
import run.nuri.getagrip.store.LocalSettingsStore
import run.nuri.getagrip.store.LocalTemplateStore
import run.nuri.getagrip.store.RecordingAlarmScheduler
import run.nuri.getagrip.store.RoomStoreGateway
import run.nuri.getagrip.store.SettingsStore
import run.nuri.getagrip.store.TemplateStore
import run.nuri.getagrip.ui.builder.BuilderMode
import run.nuri.getagrip.ui.builder.RoutineBuilderHost
import run.nuri.getagrip.ui.components.HandOrderStrip
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.LocalGripPalette
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/// The rest row's name says which rest it is, and choosing the other one is one tap on it.
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RestAfterBothHandsBuilderTests {
    @get:Rule val compose = createComposeRule()

    private val db = GetAGripDatabase.inMemory(RuntimeEnvironment.getApplication())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val settings = SettingsStore(RuntimeEnvironment.getApplication(), settingsScope)
    private val store = TemplateStore(RoomStoreGateway(db), DayClock(), settings, RecordingAlarmScheduler(), scope)

    @After fun close() { L10n.lookup = null; scope.cancel(); settingsScope.cancel(); db.close() }

    private fun show(mode: BuilderMode, dark: Boolean = false, fontScale: Float = 1f, onDone: (UUID?) -> Unit = {}) {
        val context: Context = RuntimeEnvironment.getApplication()
        L10n.lookup = { context.tr(it) }
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale),
                LocalTemplateStore provides store, LocalSettingsStore provides settings) {
                GetAGripTheme(darkTheme = dark) {
                    Box(Modifier.fillMaxSize().background(LocalGripPalette.current.field)) {
                        RoutineBuilderHost(mode = mode, onDone = onDone)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun tr(text: String) = RuntimeEnvironment.getApplication().tr(text)
    private fun row(title: String) = compose.onNode(hasContentDescription(title) and
        SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))
    private fun tapTitle(title: String) = row(title).performTouchInput { click(Offset(24f, centerY)) }
    private fun actions(title: String) = row(title).fetchSemanticsNode().config
        .getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }

    /// Everything a routine can carry, with a finished session and a second routine beside it.
    private fun seedAnExistingRoutine(): Pair<SessionTemplateEntity, WorkoutLogEntity> {
        val sets = listOf(
            SetPlan(grip = GripSpec(20, FingerSet.four, GripPosition.halfCrimp), repsPerSide = 6),
            SetPlan(grip = GripSpec(15, FingerSet.frontTwo, GripPosition.openHand), repsPerSide = 4,
                holdSeconds = 7, restSeconds = 35, targetLoKg = 8.0, targetHiKg = 9.5),
            SetPlan(grip = GripSpec(30, FingerSet.four, GripPosition.pinch), repsPerSide = 3,
                targetLoPercent = 0.4, targetHiPercent = 0.5),
        )
        val draft = RoutineDraft(
            plan = SessionPlan(name = "Daily", sets = sets, handMode = HandMode.alternateEachRep,
                startingHand = Side.right, holdSeconds = 10, restSeconds = 20, setBreakSeconds = 90,
                leadInSeconds = 3, thresholdKg = 2.5, waitForReleaseBeforeRest = false,
                pausesOutsideTargetBand = false, targetLoPercent = 0.2, targetHiPercent = 0.3),
            sessionsPerDay = 2, reminders = listOf(ReminderTime(7, 40), ReminderTime(21, 15)), remindersEnabled = true,
        ).normalized
        val routine = SessionTemplateEntity.from(draft, 1)
        val start = Instant.parse("2026-12-20T08:00:00Z")
        val log = WorkoutLogEntity.from(plan = draft.plan, templateID = routine.id, templateName = "Daily",
            sessionsPerDayTarget = 2, reps = emptyList(), startedAt = start, finishedAt = start.plusSeconds(600),
            day = DayStamp(20261220))
        runBlocking {
            db.routines().upsert(SessionTemplateEntity.from(RoutineDraft.starter.normalized, 0))
            db.routines().upsert(routine)
            db.logs().upsert(log)
            store.syncDerived()
        }
        return routine to runBlocking { db.logs().byId(log.id)!! }
    }

    @Test fun switchingAnExistingRoutineChangesItsRestAndNothingElse() {
        val (seeded, log) = seedAnExistingRoutine()
        val before = runBlocking { db.routines().all() }.associateBy { it.id }
        val original = before.getValue(seeded.id)
        var saved = false
        show(BuilderMode.Edit(seeded.id)) { saved = true }
        capture("edit-before")
        tapTitle("Rest between pulls")
        compose.onNodeWithText("Rest after both hands").performClick()
        compose.waitForIdle()
        row("Rest after both hands").assertExists()
        capture("edit-after")
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(5_000) { saved }

        val after = runBlocking { db.routines().all() }.associateBy { it.id }
        assertEquals(before.keys, after.keys)
        val changed = after.getValue(seeded.id)
        assertEquals("alternateRounds", changed.handModeRaw)
        // The whole row, so a column added later is covered too: only the hands and the edit date.
        assertEquals(original.copy(handModeRaw = "alternateRounds", updatedAt = changed.updatedAt), changed)
        for (other in before.keys - seeded.id) assertEquals(before[other], after[other])
        assertEquals(listOf(log), runBlocking { db.logs().all() })
    }

    @Test fun theChoiceBelongsToAlternatingHandsAndStartsPlain() {
        store.stashDraft(RoutineDraft.starter)
        show(BuilderMode.AddAnother)
        assertTrue("Rest after both hands" in actions("Rest between pulls"))
        // The row's own actions stay what they were on every other row.
        row("Rest between pulls").performCustomAccessibilityActionWithLabel("Rest after both hands")
        compose.waitForIdle()
        assertTrue("Rest between pulls" in actions("Rest after both hands"))
        compose.onNodeWithContentDescription("Left, right, then rest.").assertExists()

        // Still one of three hands, and choosing the one that is on changes nothing.
        compose.onNodeWithText("Alternate").performClick()
        compose.waitForIdle()
        row("Rest after both hands").assertExists()

        compose.onNodeWithText("One at a time").performClick()
        compose.waitForIdle()
        assertFalse("Rest after both hands" in actions("Rest between pulls"), "only alternating hands offer it")
        tapTitle("Rest between pulls")
        compose.onNodeWithText("Rest after both hands").assertDoesNotExist()

        compose.onNodeWithText("Alternate").performClick()
        compose.waitForIdle()
        row("Rest between pulls").assertExists()
    }

    @Test fun theMenuMarksTheRestThatIsOnAndGoesBack() {
        store.stashDraft(rounds())
        show(BuilderMode.AddAnother)
        tapTitle("Rest after both hands")
        // The menu is its own window, so its items are the only two texts with these words.
        compose.onAllNodes(hasText("Rest after both hands") and hasClickAction()).assertCountEquals(1)
        compose.onNodeWithText("Rest between pulls").performClick()
        compose.waitForIdle()
        row("Rest between pulls").assertExists()
        compose.onNodeWithContentDescription("Left, right, left, right", substring = true).assertExists()
    }

    /// The arrows say the title opens, so they are there exactly where it does, and take the tap.
    @Test @Config(qualifiers = "w412dp-h820dp-xhdpi") fun theTitleShowsThatItOpens() {
        store.stashDraft(RoutineDraft.starter)
        show(BuilderMode.AddAnother)
        val open = titleInk("Rest between pulls")
        compose.onNodeWithText("One at a time").performClick()
        val plain = titleInk("Rest between pulls")
        assertTrue(open.right > plain.right + 24, "$open beside $plain")
        compose.onNodeWithText("Both").performClick()
        assertEquals(plain, titleInk("Rest between pulls"))
        capture("both")

        compose.onNodeWithText("Alternate").performClick()
        capture("wide")
        row("Rest between pulls").performTouchInput { click(Offset(open.right - 4f, open.center.y)) }
        compose.onNode(hasText("Rest after both hands") and hasClickAction()).assertExists()
    }

    @Test @Config(qualifiers = "fr-w360dp-h740dp-xhdpi")
    fun theArrowsStandAfterTheLastWordOfATitleOfTwoLines() {
        store.stashDraft(rounds())
        show(BuilderMode.AddAnother, fontScale = 1.3f)
        val both = titleInk(tr("Rest after both hands"))
        // Two lines: the arrows are on the second one, and what they belong to is before them.
        assertTrue(both.height > 60, "$both")
        val last = titleInk(tr("Rest after both hands"), below = both.center.y)
        assertTrue(last.width > 32 * 1.3f * 2, "a word stands before the arrows: $last")
        capture("french-larger")
    }

    /// Where the title's ink is, in the row's own pixels.
    private fun titleInk(title: String, below: Float = 0f): Rect {
        compose.waitForIdle()
        val image = row(title).captureToImage().asAndroidBitmap()
        val ground = image.getPixel(0, 0)
        val ink = (0 until image.width / 2).flatMap { x -> (below.toInt() until image.height).map { x to it } }
            .filter { (x, y) -> image.getPixel(x, y) != ground }
        return Rect(ink.minOf { it.first }.toFloat(), ink.minOf { it.second }.toFloat(),
            ink.maxOf { it.first } + 1f, ink.maxOf { it.second } + 1f)
    }

    @Test fun aSetsCustomTimingSaysTheSameWithNoChoice() {
        store.stashDraft(rounds())
        show(BuilderMode.AddAnother)
        compose.onNodeWithText("Next").performClick()
        compose.onAllNodes(hasStateDescription("Collapsed") and hasClickAction())[0].performClick()
        compose.onNodeWithText("Custom timing").performScrollTo().performClick()
        compose.waitForIdle()
        row("Rest after both hands").performScrollTo().assertExists()
        assertFalse("Rest between pulls" in actions("Rest after both hands"))
        capture("custom-timing")
    }

    @Config(qualifiers = "w360dp-h668dp-xhdpi")
    @Test fun theLongerNameKeepsPageOneOnOneScreen() {
        store.stashDraft(rounds())
        show(BuilderMode.AddAnother)
        assertFitsOneScreen()
        capture("light")
    }

    @Config(qualifiers = "fr-w360dp-h668dp-xhdpi")
    @Test fun theLongerNameKeepsPageOneOnOneScreenInFrench() {
        store.stashDraft(rounds())
        show(BuilderMode.AddAnother, dark = true)
        row(tr("Rest after both hands")).assertExists()
        assertFitsOneScreen()
        capture("french-dark")
        tapTitle(tr("Rest after both hands"))
        compose.waitForIdle()
        capture("french-dark-menu", menu = true)
    }

    @Config(qualifiers = "fr-w360dp-h740dp-xhdpi")
    @Test fun theLongerNameReadsAtTheLargestText() {
        store.stashDraft(rounds())
        show(BuilderMode.AddAnother, fontScale = 2f)
        row(tr("Rest after both hands")).assertExists()
        capture("french-largest")
    }

    /// Both hands of one rep stand together, and the rest after them is the wide gap.
    @Test fun theHandMarksGroupIntoPairs() {
        compose.setContent {
            GetAGripTheme(darkTheme = false) {
                Box(Modifier.background(LocalGripPalette.current.card)) { HandOrderStrip(HandMode.alternateRounds, 3) }
            }
        }
        val gaps = gaps()
        // A left mark is solid; a right one is an outline, so its own hollow is a gap as well.
        assertEquals(8, gaps.size, "$gaps")
        val inPair = listOf(gaps[0], gaps[3], gaps[6])
        val between = listOf(gaps[2], gaps[5])
        assertTrue(inPair.max() * 4 < between.min(), "pairs must read as pairs: $gaps")
    }

    @Test fun plainAlternatingMarksStayEvenlySpaced() {
        compose.setContent {
            GetAGripTheme(darkTheme = false) {
                Box(Modifier.background(LocalGripPalette.current.card)) { HandOrderStrip(HandMode.alternateEachRep, 3) }
            }
        }
        val gaps = gaps()
        val marks = listOf(gaps[0], gaps[2], gaps[3], gaps[5], gaps[6])
        assertTrue(marks.max() - marks.min() <= 1, "$gaps")
    }

    /// The blank runs along the marks' middle, between the first ink and the last, in px.
    private fun gaps(): List<Int> {
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val strip = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
            .fetchSemanticsNode().boundsInRoot
        val y = strip.center.y.toInt()
        val right = strip.right.toInt()
        // A rounded corner of the last mark: the card behind it.
        val ground = image.getPixel(right - 1, strip.top.toInt())
        fun isInk(x: Int): Boolean {
            val pixel = image.getPixel(x, y)
            return listOf(16, 8, 0).any { abs(((pixel ushr it) and 255) - ((ground ushr it) and 255)) > 24 }
        }
        val gaps = mutableListOf<Int>()
        var run = 0
        var inked = false
        for (x in 0 until right) {
            if (isInk(x)) { if (inked && run > 0) gaps += run; inked = true; run = 0 } else run++
        }
        return gaps
    }

    private fun rounds() = RoutineDraft.starter.let {
        it.copy(plan = it.plan.copy(handMode = HandMode.alternateRounds, targetLoPercent = 0.2, targetHiPercent = 0.3,
            sets = it.plan.sets.take(4)))
    }

    private fun assertFitsOneScreen() {
        val overflow = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .fetchSemanticsNodes().maxOfOrNull { it.config[SemanticsProperties.VerticalScrollAxisRange].maxValue() } ?: 0f
        assertEquals(0f, overflow, "page 1 must not scroll on a 360 × 740 dp phone")
    }

    private fun capture(name: String, menu: Boolean = false) {
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val output = File("../../build/review/two-hands/builder-$name.png").canonicalFile
        output.parentFile?.mkdirs()
        val node = if (menu) compose.onNode(isPopup()) else compose.onAllNodes(isRoot())[0]
        output.outputStream().use {
            node.captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
