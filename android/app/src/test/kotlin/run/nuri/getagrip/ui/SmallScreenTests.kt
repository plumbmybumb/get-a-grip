// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import run.nuri.getagrip.FakeClock
import run.nuri.getagrip.RecordingProgressorClient
import run.nuri.getagrip.ble.ProgressorConnectionState
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.engine.*
import run.nuri.getagrip.inertScope
import run.nuri.getagrip.runner.*
import run.nuri.getagrip.store.*
import run.nuri.getagrip.store.ProfileID
import run.nuri.getagrip.store.Profiles
import run.nuri.getagrip.ui.builder.BuilderMode
import run.nuri.getagrip.ui.builder.RoutineBuilderHost
import run.nuri.getagrip.ui.components.PrimaryButton
import run.nuri.getagrip.ui.components.SecondaryButton
import run.nuri.getagrip.ui.components.TextButton
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.maxes.MaxMeasureScreen
import run.nuri.getagrip.ui.maxes.NewMaxDraft
import run.nuri.getagrip.ui.maxes.NewMaxSheet
import run.nuri.getagrip.ui.runner.SessionSummaryScreen
import run.nuri.getagrip.ui.share.RoutineImportSheet
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.today.CopyRoutinesSheet
import run.nuri.getagrip.ui.today.EmptyRoutineCard
import run.nuri.getagrip.ui.today.RoutineDeck
import run.nuri.getagrip.ui.units.WeightUnits
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/// The narrowest phones, in the longer language, at the largest text: what a screen is for has to
/// be on it, and every word of it whole.
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SmallScreenTests {
    @get:Rule val compose = createEmptyComposeRule()

    private enum class Phone(val size: String) { Small("w360dp-h640dp"), Usual("w411dp-h891dp"), Tablet("w800dp-h1280dp") }
    private data class Look(val phone: Phone, val french: Boolean = false, val dark: Boolean = false, val text: Float = 1f) {
        override fun toString() = "${phone.name.lowercase()}-${if (french) "fr" else "en"}-${if (dark) "dark" else "light"}-${text.toInt()}x"
    }
    private val looks = listOf(Look(Phone.Small), Look(Phone.Small, french = true, text = 2f),
        Look(Phone.Small, text = 2f, dark = true), Look(Phone.Usual, french = true, dark = true),
        Look(Phone.Usual, french = true, text = 2f), Look(Phone.Tablet), Look(Phone.Tablet, french = true, text = 2f))

    private val db = GetAGripDatabase.inMemory(RuntimeEnvironment.getApplication())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val settings = SettingsStore(RuntimeEnvironment.getApplication(), settingsScope)
    private val gateway = RoomStoreGateway(db)
    private val clock = DayClock()
    private val store = TemplateStore(gateway, clock, settings, RecordingAlarmScheduler(), scope)
    private var controller: ActivityController<ComponentActivity>? = null

    @After fun close() {
        leave()
        L10n.lookup = null
        scope.cancel(); settingsScope.cancel(); db.close()
    }

    private fun leave() {
        controller?.let { compose.runOnUiThread { it.pause().stop().destroy() } }
        controller = null
    }

    private fun show(look: Look, content: @Composable () -> Unit): Activity {
        leave()
        RuntimeEnvironment.setQualifiers(
            "${if (look.french) "fr" else "en"}-${look.phone.size}-${if (look.dark) "night" else "notnight"}-xhdpi")
        RuntimeEnvironment.setFontScale(look.text)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).also { controller = it }
        compose.runOnUiThread {
            activity.setup().visible()
            L10n.lookup = { activity.get().tr(it) }
            activity.get().setContent {
                CompositionLocalProvider(LocalTemplateStore provides store, LocalSettingsStore provides settings,
                    LocalDayClock provides clock) {
                    GetAGripTheme(darkTheme = look.dark) {
                        Box(Modifier.fillMaxSize().background(LocalGripPalette.current.field)) { content() }
                    }
                }
            }
        }
        compose.waitForIdle()
        return activity.get()
    }

    private val shared get() = RoutineDraft.starter.let { it.copy(plan = it.plan.copy(name = "Echauffement du matin")) }

    @Test fun theImportSheetOpensWithItsAnswerOnScreen() {
        for (look in looks) {
            val activity = show(look) { RoutineImportSheet(shared, onEdit = {}) {} }
            compose.picture(activity, "small/1-import-$look")
            for (answer in if (look.french) listOf("Ajouter à mes routines", "Modifier avant d'ajouter", "Pas maintenant")
                else listOf("Add to my routines", "Edit before adding", "Not now")) {
                compose.onNode(hasText(answer) and hasClickAction()).assertIsWhole()
            }
        }
    }

    @Test fun theWaysToANewRoutineStayWhole() {
        for (look in looks) for (first in listOf(true, false)) {
            val activity = show(look) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 20.dp)) {
                    if (first) EmptyRoutineCard(Modifier.padding(horizontal = 20.dp),
                        onBuild = {}, onScan = {}, onCreateWithAI = {}, onCopy = {})
                    else RoutineDeck(routines = emptyList(), templates = store, onCopy = {})
                }
            }
            for (way in if (look.french) listOf("Scanner une routine", "Créer avec l'IA", "Copier d'un profil")
                else listOf("Scan a routine", "Create with AI", "Copy from a profile")) {
                val text = hasText(way)
                compose.onNode(text and hasClickAction()).performScrollTo().assertIsWhole()
                assertFalse(compose.isCut(text), "$look: $way")
            }
            compose.picture(activity, "small/7-new-$look-${if (first) "first" else "another"}")
        }
    }

    @Test fun theRoutinesToCopyKeepTheirAnswerOnScreen() {
        val sources = listOf(
            Profiles.RoutineSource(ProfileID.own, "Me", listOf(shared, RoutineDraft.maxDay)),
            Profiles.RoutineSource(ProfileID(UUID.randomUUID()), "Samantha-Josephine", listOf(shared)))
        for (look in looks) {
            val activity = show(look) { CopyRoutinesSheet(sources) {} }
            for (index in 0..2) compose.onNodeWithTag("copyRoutines.row.$index").performScrollTo().assertIsWhole()
            compose.onNodeWithTag("copyRoutines.row.2").performClick()
            compose.onNodeWithTag("copyRoutines.copy").assertIsWhole().assertIsEnabled()
            compose.onNodeWithTag("copyRoutines.row.0").performScrollTo()
            compose.waitForIdle()
            compose.picture(activity, "small/5-copy-$look")
        }
    }

    private fun outcome(): SessionOutcome {
        val grip = GripSpec(20, FingerSet.four)
        val reps = (0 until 4).flatMap { set -> (0 until 4).map { i ->
            RepSummary(set, i, if (i % 2 == 0) Side.left else Side.right, if (set == 0) grip else GripSpec(20, FingerSet.frontTwo),
                7, 7.0, 31.2, 28.4, outcome = RepOutcome.completed) } }
        return SessionOutcome(SessionPlan(name = "Daily"), "Daily", reps, Instant.now(), Instant.now(), 31.2, 27.3, 112.0, 16, 16,
            false, GaugeKind.progressor, true, listOf(MaxCandidate(grip, Side.left, 31.2, previous = 29.0)), id = UUID.randomUUID())
    }

    /// Behind the two fixed buttons, a list that opened looks like a tap that did nothing.
    @Test fun whatOpensAfterASessionComesIntoView() {
        for (look in looks) {
            val activity = show(look) { SessionSummaryScreen(outcome(), 2) { _, _ -> true } }
            compose.picture(activity, "small/2-summary-$look-shut")
            val save = compose.onNode(hasText(if (look.french) "Enregistrer et terminer" else "Save and finish") and hasClickAction())
                .assertIsWhole().fetchSemanticsNode().boundsInRoot
            for ((header, opened) in listOf(
                (if (look.french) "Nouveaux pics à examiner" else "New peaks to review") to hasContentDescription("31.2 kg", substring = true),
                (if (look.french) "Séries" else "Sets") to
                    hasContentDescription(if (look.french) "Main gauche" else "Left hand", substring = true))) {
                compose.onNode(hasClickAction() and (hasText(header) or hasContentDescription(header))).performScrollTo().performClick()
                compose.waitForIdle()
                val first = compose.onAllNodes(opened).onLast().assertIsWhole().fetchSemanticsNode().boundsInRoot
                assertTrue(first.bottom <= save.top, "$look: $header at $first, the button at $save")
                compose.picture(activity, "small/2-summary-$look-${if (header.startsWith("S")) "sets" else "peaks"}")
            }
        }
    }

    private fun pulledOnce(look: Look, before: (Activity) -> Unit = {}): Activity {
        val client = RecordingProgressorClient()
        val fake = FakeClock()
        val device = DeviceStore(client = client, scope = inertScope(), clock = fake)
        client.setState(ProgressorConnectionState.Connected)
        var index = 0
        fun sample(kg: Double) {
            index += 1
            fake.uptime = 10.0 + index / 80.0
            fake.wall = 1_000.0 + index / 80.0
            client.emit(ProgressorEvent.Sample(ForceSample(kg, (index * 12_500).toUInt())))
        }
        val activity = show(look) {
            CompositionLocalProvider(LocalDeviceStore provides device) {
                MaxMeasureScreen(GripSpec(), initialSide = Side.left, onSave = { null }, onClose = {}, savedMax = { null })
            }
        }
        before(activity)
        compose.runOnIdle { for (kg in listOf(30.0, 34.5, 32.0)) { repeat(4) { sample(kg) }; repeat(90) { sample(0.2) } } }
        compose.mainClock.advanceTimeBy(50)
        return activity
    }

    @Test fun aHandNotMeasuredYetSaysSoInFull() {
        for (look in looks) pulledOnce(look) { activity ->
            compose.assertWordsFit("max.measure.left")
            compose.assertWordsFit("max.measure.right")
            val hands = listOf("left", "right").map { compose.onNodeWithTag("max.measure.$it").fetchSemanticsNode().size }
            assertEquals(hands[0], hands[1])
            compose.picture(activity, "small/3-measure-$look")
        }
    }

    @Test fun aReviewedPullKeepsItsNumberInOnePiece() {
        for (look in looks) {
            val activity = pulledOnce(look)
            // Only the smallest phone at the largest text has to scroll to it.
            compose.onNodeWithTag("max.measure.save").apply { if (look.phone == Phone.Small && look.text > 1) performScrollTo() }
                .performClick()
            compose.mainClock.advanceTimeBy(500)
            compose.waitForIdle()
            for (words in listOf(WeightUnits.text(34.5), if (look.french) "Tirage 2" else "Pull 2", if (look.french) "MEILLEUR" else "BEST")) {
                assertEquals(1, compose.lines(hasText(words)), "$look: $words")
            }
            compose.picture(activity, "small/4-review-$look")
        }
    }

    /// A capsule around several lines is an oval, and its ends cut the first letter of each.
    @Test fun roundedEndsNeverReachTheLettersOfALongLabel() {
        val marks = listOf("text", "primary", "secondary")
        show(Look(Phone.Small, text = 2f)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {}, Modifier.fillMaxWidth().testTag(marks[0]), contentPadding = PaddingValues(vertical = 8.dp)) {
                    Box(Modifier.fillMaxWidth().height(180.dp).background(Color.Red))
                }
                val label = "Import into the longest name anybody could have given to one"
                PrimaryButton(label, Modifier.testTag(marks[1])) {}
                SecondaryButton(label, Modifier.testTag(marks[2])) {}
            }
        }
        val drawn = compose.onNodeWithTag(marks[0]).captureToImage().asAndroidBitmap()
        // Two points in from the edge, where a first letter starts, on the first line's own height.
        assertEquals(android.graphics.Color.RED, drawn.getPixel(4, 2 * 14), "the first letter of a text button")
        for (tag in marks.subList(1, 3)) {
            val button = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
            assertTrue(button.height > 2 * 120, "several lines")
            // On the first line, where its text may start.
            val (x, y) = 2 * 16 to 2 * 12
            assertEquals(button.getPixel(button.width / 2, y / 2), button.getPixel(x, y), tag)
        }
    }

    @Test fun theBuildersWordsAndFingersStayWhole() {
        for (look in looks) {
            store.stashDraft(RoutineDraft.starter)
            val activity = show(look) { RoutineBuilderHost(mode = BuilderMode.AddAnother, onDone = {}) }
            fun title(text: String) = assertEquals(1, compose.lines(hasText(text)), "$look: $text")
            title(if (look.french) "Rythme" else "Rhythm")
            compose.onNode(hasText(if (look.french) "Charge cible" else "Target load") and hasClickAction()).performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(if (look.french) "% du max" else "% of max").performScrollTo().performClick()
            compose.waitForIdle()
            val custom = hasText(if (look.french) "Personnalisé" else "Custom")
            compose.onNode(custom and hasClickAction()).performScrollTo()
            assertEquals(1, compose.lines(custom), "$look: Custom")
            compose.picture(activity, "small/6-builder-$look-target")
            compose.onNodeWithText(if (look.french) "Suivant" else "Next").performClick()
            compose.waitForIdle()
            title(if (look.french) "Séries" else "Sets")
            compose.picture(activity, "small/6-builder-$look-sets")

            val fingers = show(look) {
                NewMaxSheet(remember { NewMaxDraft() }, onMeasure = { _, _, _ -> }, onEnter = {}, onShared = {}, onClose = {})
            }
            val pips = hasContentDescription(if (look.french) "inclus" else "included", substring = true) and hasClickAction()
            compose.onAllNodes(pips).onFirst().performScrollTo()
            val bars = compose.onAllNodes(pips).fetchSemanticsNodes().map { it.boundsInRoot }.filter { it.height > it.width }
            assertEquals(4, bars.size)
            bars.zipWithNext { one, next -> assertTrue(next.left - one.right >= 2 * 8, "$look: $bars") }
            compose.picture(fingers, "small/6-fingers-$look")
        }
    }
}

/// How many lines the text is drawn on.
private fun ComposeTestRule.lines(text: SemanticsMatcher) = layout(text).lineCount

/// Ended in "…".
private fun ComposeTestRule.isCut(text: SemanticsMatcher) = layout(text).let { it.isLineEllipsized(it.lineCount - 1) }

private fun ComposeTestRule.layout(text: SemanticsMatcher): TextLayoutResult {
    val layouts = mutableListOf<TextLayoutResult>()
    onNode(text and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
        .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
    return layouts.single()
}
