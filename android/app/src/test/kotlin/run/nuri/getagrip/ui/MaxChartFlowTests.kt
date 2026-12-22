// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.
package run.nuri.getagrip.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import run.nuri.getagrip.data.CriticalForceRecordEntity
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.data.MaxRecordEntity
import run.nuri.getagrip.data.WorkoutLogEntity
import run.nuri.getagrip.engine.*
import run.nuri.getagrip.store.*
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.maxes.MaxesTabScreen
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.units.WeightUnit
import run.nuri.getagrip.ui.units.WeightUnits
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/// The open Benchmarks card's chart, on the real screen over a real store.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MaxChartFlowTests {
    @get:Rule val compose = createComposeRule()
    private val grip = GripSpec()
    private val zone = ZoneId.of("Europe/Paris")
    private val originalZone = TimeZone.getDefault()
    private val originalUnits = WeightUnits.current
    private val originalLookup = L10n.lookup
    private var cleanup: (() -> Unit)? = null

    @Before fun paris() = TimeZone.setDefault(TimeZone.getTimeZone(zone))

    @After fun close() {
        cleanup?.invoke()
        TimeZone.setDefault(originalZone)
        WeightUnits.current = originalUnits
        L10n.lookup = originalLookup
    }

    private fun at(local: String): Instant = LocalDateTime.parse(local).atZone(zone).toInstant()

    private fun max(side: Side, kg: Double, local: String) =
        MaxRecordEntity.from(grip, kg, MaxSource.measured, side, at(local))

    private fun test(side: Side, kg: Double, local: String) = CriticalForceRecordEntity(
        sideRaw = side.rawValue, recordedAt = at(local), criticalForceKg = kg, maxAtTestKg = kg * 2)

    private fun show(
        maxes: List<MaxRecordEntity>,
        tests: List<CriticalForceRecordEntity> = emptyList(),
        fontScale: Float = 1f,
        dark: Boolean = false,
        unit: WeightUnit = WeightUnit.kg,
    ) {
        val db = GetAGripDatabase.inMemory(RuntimeEnvironment.getApplication())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val feedScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val store = TemplateStore(RoomStoreGateway(db), DayClock(), InMemoryRoutineSettings(),
            RecordingAlarmScheduler(), scope)
        val feed = HistoryFeed(object : HistorySource {
            override suspend fun allLogs() = emptyList<WorkoutLogEntity>()
            override suspend fun allMaxes() = maxes
        }, feedScope, processingDispatcher = Dispatchers.Unconfined).also { it.refresh() }
        runBlocking {
            maxes.forEach { db.maxes().upsert(it) }
            tests.forEach { db.criticalForce().upsert(it) }
            store.syncDerived()
        }
        cleanup = { scope.cancel(); feedScope.cancel(); db.close() }
        WeightUnits.current = unit
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalTemplateStore provides store, LocalHistoryFeed provides feed,
                LocalDensity provides Density(density.density, fontScale)) {
                GetAGripTheme(darkTheme = dark) {
                    MaxesTabScreen(onAddMax = {}, onMeasure = { _, _, _ -> }, onEdit = {}, feed = feed)
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("maxes.card.${grip.key}").performClick()
        compose.waitForIdle()
    }

    private fun french() {
        val context = RuntimeEnvironment.getApplication()
        L10n.lookup = { context.tr(it) }
    }

    private fun capture(name: String) {
        val file = java.io.File("../../build/review/max-chart/$name").canonicalFile
        file.parentFile?.mkdirs()
        file.outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap()
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    // MARK: - A shared-only grip: today's drawing

    private val shared = listOf(
        max(Side.both, 58.0, "2026-06-03T18:00"), max(Side.both, 61.5, "2026-07-01T18:00"),
        max(Side.both, 60.0, "2026-08-12T18:00"), max(Side.both, 63.4, "2026-08-12T18:10"),
        max(Side.both, 66.2, "2026-09-20T18:00"), max(Side.both, 65.1, "2026-10-18T18:00"),
    )
    private val sharedTests = listOf(
        test(Side.both, 24.0, "2026-07-05T18:00"), test(Side.both, 26.5, "2026-10-20T18:00"))

    @Test fun sharedOnly() {
        show(shared); capture("shared-kg.png")
        compose.onNodeWithTag("maxes.chart").assertDoesNotExist()
        compose.onNodeWithContentDescription("${grip.spoken}. Best 66.2 kg · down 1.1 kg since 20 Sep").assertExists()
    }
    @Test fun sharedOnlyDarkPounds() { show(shared, dark = true, unit = WeightUnit.lb); capture("shared-dark-lb.png") }
    @Test fun sharedWithCriticalForce() { show(shared, sharedTests); capture("shared-cf.png") }
    @Test fun sharedOnlyTwoAttemptsOneDay() { show(shared.subList(2, 4)); capture("shared-one-day.png") }

    @Test
    @Config(qualifiers = "fr-w393dp-h852dp-xhdpi")
    fun sharedFrenchHugeText() { french(); show(shared, sharedTests, fontScale = 2f); capture("shared-cf-fr-200.png") }

    // MARK: - Hands

    private val split = listOf(
        max(Side.left, 30.5, "2026-06-03T18:00"), max(Side.right, 27.0, "2026-06-03T18:06"),
        max(Side.left, 32.0, "2026-07-08T18:00"), max(Side.right, 28.4, "2026-07-08T18:06"),
        // One visit past midnight: two attempts, and the day it belongs to is the 19th.
        max(Side.left, 33.0, "2026-08-19T23:50"), max(Side.left, 31.2, "2026-08-20T00:10"),
        max(Side.right, 29.5, "2026-08-20T00:20"),
        max(Side.left, 34.1, "2026-10-14T18:00"), max(Side.right, 31.0, "2026-10-14T18:06"),
    )
    private val withShared = listOf(max(Side.both, 45.0, "2026-05-10T18:00"),
        max(Side.both, 47.5, "2026-07-08T18:20")) + split
    private val handTests = listOf(
        test(Side.left, 14.2, "2026-07-08T19:00"), test(Side.right, 13.0, "2026-07-08T19:10"),
        test(Side.left, 15.6, "2026-10-14T19:00"), test(Side.right, 14.1, "2026-10-14T19:10"))

    private fun plot() = compose.onNodeWithTag("maxes.chart.plot", useUnmergedTree = true)
    private fun pick(fraction: Float) {
        plot().performTouchInput { click(Offset(width * fraction, height / 2f)) }
        compose.waitForIdle()
    }

    /// The picked day as TalkBack hears it, or null while nothing is picked.
    private fun readout(): String? =
        if (compose.onAllNodesWithTag("maxes.chart.reading", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) null
        else spokenDay()

    private fun spokenDay() = compose.onNodeWithTag("maxes.chart").fetchSemanticsNode()
        .config[SemanticsProperties.StateDescription].replace(DisplayText.NBSP, ' ')

    @Test fun aTapReadsTheNearestDayAndTheSameTapClearsIt() {
        show(withShared, handTests)
        assertNull(readout())
        pick(0.9f)
        assertEquals("Oct 14, Left 34.1 kg, Right 31.0 kg, Critical force Left 15.6 kg, " +
            "Critical force Right 14.1 kg", readout())
        // Only what was measured that day: the first shared max stands alone.
        pick(0.02f)
        assertEquals("May 10, Shared max 45.0 kg", readout())
        pick(0.02f)
        assertNull(readout())
    }

    @Test fun aDragReadsEachDayItCrossesAndStaysWhereItLifts() {
        show(split)
        val top = plot().fetchSemanticsNode().positionInRoot.y
        plot().performTouchInput { down(Offset(width * 0.1f, height / 2f)); moveBy(Offset(width * 0.2f, 0f)) }
        assertEquals("Jul 8, Left 32.0 kg, Right 28.4 kg", readout())
        // The attempts either side of midnight are one visit, on the evening it began.
        plot().performTouchInput { moveTo(Offset(width * 0.55f, height / 2f)) }
        assertEquals("Aug 19, Left 33.0 kg, Right 29.5 kg", readout())
        // Down as well as across, once the drag is the chart's.
        plot().performTouchInput { moveTo(Offset(width * 0.95f, height * 2f)); up() }
        assertEquals("Oct 14, Left 34.1 kg, Right 31.0 kg", readout())
        assertEquals(top, plot().fetchSemanticsNode().positionInRoot.y, "The plot never moves under the finger")
    }

    @Test
    @Config(qualifiers = "w393dp-h480dp-xhdpi")
    fun aSwipeUpThatStartsOnTheChartScrollsThePage() {
        show(split)
        val before = plot().fetchSemanticsNode().positionInRoot.y
        plot().performTouchInput {
            down(Offset(width / 2f, height * 0.7f))
            // A thumb's swipe is never quite straight.
            repeat(8) { moveBy(Offset(3f, -20f)) }
            up()
        }
        compose.waitForIdle()
        val after = plot().fetchSemanticsNode().positionInRoot.y
        assertTrue(after < before - 40f, "the page should have scrolled: $before to $after")
        assertNull(readout(), "a scroll must not pick a day")
    }

    @Test fun talkBackHearsEachHandsBestAndTrendAndStepsThroughTheDays() {
        show(withShared, handTests)
        val chart = compose.onNodeWithTag("maxes.chart")
        chart.assertContentDescriptionEquals("${grip.spoken}. " +
            "Left, Best 34.1 kg · up 1.1 kg since 19 Aug. Right, Best 31.0 kg · up 1.5 kg since 19 Aug. " +
            "Shared max, Best 47.5 kg · up 2.5 kg since 10 May. Critical force up 1.1 kg since 8 Jul")
        assertEquals("Oct 14, Left 34.1 kg, Right 31.0 kg, Critical force Left 15.6 kg, " +
            "Critical force Right 14.1 kg", spokenDay())
        // TalkBack asks for a step's worth more or less, not for a day.
        fun step(by: Float) {
            val at = chart.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
            chart.performSemanticsAction(SemanticsActions.SetProgress) { it(at + by) }
            compose.waitForIdle()
        }
        step(-1f)
        assertEquals("Aug 19, Left 33.0 kg, Right 29.5 kg", readout())
        step(-0.05f)
        assertEquals("Jul 8, Left 32.0 kg, Right 28.4 kg, Shared max 47.5 kg, Critical force Left 14.2 kg, " +
            "Critical force Right 13.0 kg", readout())
        step(1f)
        assertEquals("Aug 19, Left 33.0 kg, Right 29.5 kg", readout())
    }

    /// Several attempts in one visit are one day: nothing to draw a line through.
    @Test fun oneVisitDrawsNoChart() {
        show(split.take(2) + max(Side.left, 31.0, "2026-06-03T18:10"))
        plot().assertDoesNotExist()
        compose.onNodeWithTag("maxes.current.${grip.key}.left").assertIsDisplayed()
    }

    /// Only a hand's MAX changes the chart.
    @Test fun sharedWithCriticalForceByHand() {
        show(shared, handTests); capture("shared-cf-hands.png")
        compose.onNodeWithTag("maxes.chart").assertDoesNotExist()
    }
    @Test fun criticalForceByHandAlone() { show(emptyList(), handTests); capture("shared-none-cf-hands.png") }
    @Test fun leftOnly() { show(split.filter { it.side == Side.left }); pick(0.55f); capture("hands-left-only.png") }
    @Test fun handsPounds() { show(split, unit = WeightUnit.lb); pick(0.3f); capture("hands-lb.png") }

    @Test fun handsLight() { show(split); capture("hands.png"); pick(0.55f); capture("hands-picked.png") }
    @Test fun handsDark() { show(split, dark = true); pick(0.55f); capture("hands-dark.png") }
    @Test fun handsWithShared() { show(withShared); pick(0.4f); capture("hands-shared.png") }
    @Test fun handsWithEverything() { show(withShared, handTests); pick(0.9f); capture("hands-all.png") }

    @Test
    @Config(qualifiers = "fr-w393dp-h852dp-xhdpi")
    fun handsFrench() { french(); show(withShared); pick(0.4f); capture("hands-fr.png") }

    @Test
    @Config(qualifiers = "fr-w360dp-h1400dp-xhdpi")
    fun handsFrenchHugeText() {
        french(); show(withShared, handTests, fontScale = 2f); capture("hands-fr-200.png")
        pick(0.9f); capture("hands-fr-200-picked.png")
    }
}
