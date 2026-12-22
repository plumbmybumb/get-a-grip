// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.
package run.nuri.getagrip.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import run.nuri.getagrip.FakeClock
import run.nuri.getagrip.RecordingProgressorClient
import run.nuri.getagrip.ble.ProgressorConnectionState
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.data.MaxRecordEntity
import run.nuri.getagrip.engine.CriticalForceHands
import run.nuri.getagrip.engine.DisplayText
import run.nuri.getagrip.engine.FingerSet
import run.nuri.getagrip.engine.GripPosition
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.engine.MaxSource
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.inertScope
import run.nuri.getagrip.runner.CueSink
import run.nuri.getagrip.store.DayClock
import run.nuri.getagrip.store.DeviceStore
import run.nuri.getagrip.store.HistoryFeed
import run.nuri.getagrip.store.InMemoryRoutineSettings
import run.nuri.getagrip.store.LocalDeviceStore
import run.nuri.getagrip.store.LocalHistoryFeed
import run.nuri.getagrip.store.LocalSettingsStore
import run.nuri.getagrip.store.LocalTemplateStore
import run.nuri.getagrip.store.RecordingAlarmScheduler
import run.nuri.getagrip.store.RoomStoreGateway
import run.nuri.getagrip.store.SettingsStore
import run.nuri.getagrip.store.TemplateStore
import run.nuri.getagrip.store.asHistorySource
import run.nuri.getagrip.ui.criticalforce.CriticalForceSession
import run.nuri.getagrip.ui.criticalforce.CriticalForceStage
import run.nuri.getagrip.ui.criticalforce.CriticalForceTestRequest
import run.nuri.getagrip.ui.criticalforce.CriticalForceTestScreen
import run.nuri.getagrip.ui.maxes.LiveMaxSession
import run.nuri.getagrip.ui.maxes.MaxEditSheet
import run.nuri.getagrip.ui.maxes.MaxMeasureScreen
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.units.WeightUnit
import run.nuri.getagrip.ui.units.WeightUnits
import kotlin.math.exp
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/// Every screen that takes a number or saves one says whose it is while it is not yours, and
/// nothing at all while it is.
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h820dp-notnight-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WhoseNumberTests {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private enum class Place { measure, review, timedReview, setup, testing, result, bothResults, edit }

    private val app = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val db = GetAGripDatabase.inMemory(app)
    private val gateway = RoomStoreGateway(db)
    private val templates = TemplateStore(gateway, DayClock(), InMemoryRoutineSettings(), RecordingAlarmScheduler(), scope)
    private val feed = HistoryFeed(gateway.asHistorySource(), scope)
    private val settings = SettingsStore(app, scope)
    private val clock = FakeClock()
    private val client = RecordingProgressorClient()
    private val device = DeviceStore(client = client, scope = inertScope(), clock = clock)
    private val visits = CoroutineScope(UnconfinedTestDispatcher())

    private var name: String? by mutableStateOf(null)
    private var place: Place? by mutableStateOf(null)
    private var grip = GripSpec()

    @After fun close() {
        scope.cancel()
        visits.cancel()
        db.close()
    }

    // MARK: - Getting there

    private fun start(grip: GripSpec = GripSpec()) {
        this.grip = grip
        WeightUnits.current = WeightUnit.kg
        client.setState(ProgressorConnectionState.Connected)
        runBlocking {
            db.maxes().upsert(MaxRecordEntity.from(grip, 20.5, MaxSource.measured, Side.left))
            db.maxes().upsert(MaxRecordEntity.from(grip, 21.8, MaxSource.measured, Side.right))
            templates.syncDerived()
        }
        compose.setContent {
            CompositionLocalProvider(LocalDeviceStore provides device, LocalTemplateStore provides templates,
                LocalHistoryFeed provides feed, LocalSettingsStore provides settings, LocalExtraName provides name) {
                GetAGripTheme {
                    Surface(Modifier.fillMaxSize(), color = LocalGripPalette.current.field) {
                        key(place) { place?.let { Screen(it) } }
                    }
                }
            }
        }
    }

    private val tests = Place.entries.associateWith { place ->
        CriticalForceTestRequest(
            grip = GripSpec(), scope = visits,
            hands = if (place == Place.bothResults) CriticalForceHands.OneAtATime(Side.left)
                else CriticalForceHands.Single(Side.left),
            newSession = { CriticalForceSession(CoroutineScope(StandardTestDispatcher()), CueSink { }, clock) },
        )
    }

    private val pulls = Place.entries.associateWith { place ->
        LiveMaxSession(bothTogether = false, side = Side.left, windowSeconds = if (place == Place.timedReview) 10 else 0)
    }

    @Composable
    private fun Screen(place: Place) = when (place) {
        Place.measure, Place.review, Place.timedReview ->
            MaxMeasureScreen(grip, onSave = { null }, onClose = {}, savedMax = { null }, session = pulls.getValue(place))
        Place.edit -> MaxEditSheet(grip, onClose = {})
        else -> CriticalForceTestScreen(tests.getValue(place), onClose = {})
    }

    private fun show(place: Place) {
        val test = tests.getValue(place)
        compose.runOnIdle {
            // One gauge, and the test before it may have been left loaded.
            this.place = null
            test.grip = grip
            clock.wall += 60
            when (place) {
                Place.testing, Place.result, Place.bothResults -> if (test.stage == CriticalForceStage.Setup) test.start(device)
                Place.review, Place.timedReview -> if (!pulls.getValue(place).reviewing) pulls.getValue(place).run {
                    for (kg in listOf(30.0, 34.0)) {
                        repeat(1_000) { sample(kg) }
                        repeat(120) { sample(0.2) }
                    }
                    reviewing = true
                }
                else -> Unit
            }
        }
        compose.runOnIdle {
            when (place) {
                Place.testing -> test.pull(upTo = 24.0)
                Place.result, Place.bothResults -> if (test.results.isEmpty()) {
                    test.pull()
                    if (test.awaitingNextHand) {
                        test.startNextHand(device)
                        test.pull()
                    }
                }
                else -> Unit
            }
            this.place = place
        }
        compose.waitForIdle()
    }

    private var at = 0.0
    private fun LiveMaxSession.sample(kg: Double) {
        at += 1.0 / 80
        receive(DeviceStore.TracePoint(kg, at))
    }

    /// The hand's 24 pulls, or as many as start before `upTo` seconds.
    private fun CriticalForceTestRequest.pull(upTo: Double = 238.0) {
        val start = clock.wall
        for (step in 0..(upTo * 40).toInt()) {
            val rel = step / 40.0
            val rep = (rel / 10).toInt()
            val kg = if (step == 0) 30.0 else if (rep < 24 && rel - rep * 10 < 7) 20 + 20 * exp(-rep / 5.0) else 0.0
            clock.wall = start + rel
            device.onTracePoint?.invoke(DeviceStore.TracePoint(kg, clock.wall))
            if (step % 4 == 0) {
                session.tick()
                Snapshot.sendApplyNotifications()
            }
        }
        clock.wall += 1.0
    }

    private fun shows(text: String) =
        compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /// Whole: nothing of it cut, by its own lines or by what it stands in.
    private fun assertReadsWhole(text: String) {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        val layout = layouts.single()
        assertFalse(layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized), "$text is cut off")
        assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, 1f, "$text is cut off")
        assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, 1f, "$text is cut off")
    }

    private fun shot(folder: String, place: Place) = compose.picture(compose.activity, "whose/$folder/${place.ordinal + 1}-$place")

    // MARK: - The words

    private val nbsp = DisplayText.NBSP

    @Test fun somebodyElsesNumbersSayWhoseTheyAre() {
        name = "Sam"
        start()
        show(Place.measure)
        assertReadsWhole("Sam$nbsp· ${grip.displayName}")
        show(Place.review)
        assertReadsWhole("Sam")
        show(Place.timedReview)
        assertReadsWhole("Sam$nbsp· 10 s averages")
        show(Place.setup)
        assertReadsWhole("Sam")
        show(Place.result)
        compose.onNodeWithContentDescription("Sam. Critical force", substring = true).assertIsDisplayed()
        show(Place.bothResults)
        assertReadsWhole("SAM$nbsp· CRITICAL FORCE")
        show(Place.edit)
        assertReadsWhole("Sam")
        assertReadsWhole(grip.displayName)
    }

    @Test fun yoursSayNothing() {
        start()
        val said = mapOf(
            Place.measure to grip.displayName, Place.edit to grip.displayName, Place.timedReview to "10 s averages",
            Place.review to "Review pulls", Place.setup to "Critical force", Place.bothResults to "CRITICAL FORCE",
        )
        said.forEach { (place, text) ->
            show(place)
            compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
        }
        show(Place.result)
        compose.onNodeWithContentDescription("Critical force", substring = true).assertIsDisplayed()
        assertFalse(shows("·$nbsp"))
    }

    /// The panel speaks as one, so only its picture can say that the name is on it.
    @Test fun theNameIsOnThePanelWhileTheTestRuns() {
        start()
        show(Place.testing)
        assertEquals(CriticalForceStage.Testing, tests.getValue(Place.testing).stage)
        val yours = compose.onNodeWithTag("cf.panel").fetchSemanticsNode().size
        shot("panel-yours", Place.testing)
        compose.runOnIdle { name = LONG_NAME }
        shot("panel-theirs", Place.testing)
        val theirs = compose.onNodeWithTag("cf.panel").fetchSemanticsNode().size
        assertTrue(theirs.height >= yours.height)
        assertEquals(yours.width, theirs.width)
    }

    // MARK: - What it looks like

    @Test fun nothingOfYoursMoved() = everyPlace("yours", null, GripSpec())

    @Test fun aShortNameInLight() = everyPlace("sam", "Sam", GripSpec())

    @Test fun aLongNameAndGripInLight() = everyPlace("long")

    @Test @Config(qualifiers = "fr-w360dp-h640dp-night-xhdpi")
    fun aLongNameInFrenchInTheDarkOnASmallPhone() = everyPlace("small-dark-fr")

    @Test @Config(qualifiers = "w360dp-h640dp-notnight-xhdpi")
    fun aLongNameAtTheLargestTextOnASmallPhone() {
        RuntimeEnvironment.setFontScale(2f)
        everyPlace("small-largest")
    }

    @Test @Config(qualifiers = "fr-w393dp-h820dp-night-xhdpi")
    fun aLongNameAtTheLargestTextInFrench() {
        RuntimeEnvironment.setFontScale(2f)
        everyPlace("largest-dark-fr")
    }

    @Test @Config(qualifiers = "w840dp-h1180dp-notnight-mdpi")
    fun aLongNameOnATablet() = everyPlace("tablet")

    private fun everyPlace(folder: String, name: String? = LONG_NAME, grip: GripSpec = LONG_GRIP) {
        this.name = name
        start(grip)
        for (place in Place.entries) {
            show(place)
            shot(folder, place)
            if (name != null) when (place) {
                Place.measure -> assertReadsWhole("$name$nbsp· ${grip.displayName}")
                Place.review, Place.setup, Place.edit -> assertReadsWhole(name)
                Place.timedReview -> assertReadsWhole("$name$nbsp· ${L10n.tr("%d s averages", 10)}")
                else -> Unit
            }
        }
    }

    private companion object {
        /// Twenty letters.
        const val LONG_NAME = "Maximilian-Alexander"

        /// The longest of the built-in ones: fingers no climber has a word for, spelled out.
        val LONG_GRIP = GripSpec(edgeMM = 60, fingers = FingerSet.four.subtracting(FingerSet.ring).union(FingerSet.thumb),
            position = GripPosition.halfCrimp)
    }
}
