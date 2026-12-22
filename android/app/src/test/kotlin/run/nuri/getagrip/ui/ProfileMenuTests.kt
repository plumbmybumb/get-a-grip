// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import run.nuri.getagrip.FakeClock
import run.nuri.getagrip.GetAGripApplication
import run.nuri.getagrip.MainActivity
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.data.MaxRecordEntity
import run.nuri.getagrip.data.SessionTemplateEntity
import run.nuri.getagrip.data.WorkoutLogEntity
import run.nuri.getagrip.engine.CriticalForceHands
import run.nuri.getagrip.engine.DayStamp
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.MaxSource
import run.nuri.getagrip.engine.RepSummary
import run.nuri.getagrip.engine.RoutineDraft
import run.nuri.getagrip.engine.RoutineShare
import run.nuri.getagrip.engine.RunnerEvent
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.runner.CueSink
import run.nuri.getagrip.runner.FinishedSessionDraft
import run.nuri.getagrip.runner.FinishedSessionDraftStore
import run.nuri.getagrip.runner.RunnerSession
import run.nuri.getagrip.runner.WorkoutViewModel
import run.nuri.getagrip.store.ProfileID
import run.nuri.getagrip.store.ProfileList
import run.nuri.getagrip.store.ProfileWorld
import run.nuri.getagrip.store.Profiles
import run.nuri.getagrip.store.ReminderAlarms
import run.nuri.getagrip.store.settingsDataStore
import run.nuri.getagrip.ui.builder.BuilderMode
import run.nuri.getagrip.ui.criticalforce.CriticalForceSession
import run.nuri.getagrip.ui.criticalforce.CriticalForceTestRequest
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The real app and the menu that changes who is training: what it shows, what a change
 * must wait for, and what each launch opens on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-notnight-xhdpi", application = GetAGripApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProfileMenuTests {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var application: GetAGripApplication
    private lateinit var controller: ActivityController<MainActivity>
    private val alex = ProfileID(UUID.fromString("11111111-2222-3333-4444-555555555555"))
    private val opened = mutableSetOf<ProfileWorld>()

    @Before fun findTheApp() {
        application = ApplicationProvider.getApplicationContext()
        shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After fun closeActualApp() {
        if (::controller.isInitialized) compose.runOnUiThread { controller.pause().stop().destroy() }
        opened += application.profiles.own
        opened += application.profiles.active
        application.gaugeScope.cancel()
        application.storeScope.cancel()
        opened.forEach { it.database.close() }
        runBlocking { application.settingsDataStore.edit { it.clear() } }
    }

    // MARK: - What an earlier run left on disk

    private fun routine(name: String, order: Int = 0, reminders: Boolean = true) = SessionTemplateEntity.from(
        RoutineDraft.blank(name).copy(
            remindersEnabled = reminders,
            plan = SessionPlan(name = name, sets = listOf(SetPlan(repsPerSide = 3)), holdSeconds = 4, leadInSeconds = 0)), order)

    private fun sessions(template: SessionTemplateEntity, days: Int) = (0 until days).map { back ->
        val at = Instant.now().minusSeconds(back * 86_400L)
        WorkoutLogEntity.from(
            plan = template.plan, templateID = template.id, templateName = template.name, sessionsPerDayTarget = 2,
            reps = List(3) { RepSummary(grip = GripSpec(), side = Side.both, heldSeconds = 4.0, targetSeconds = 4,
                avgKg = 12.0, peakKg = 14.0) },
            startedAt = at.minusSeconds(600), finishedAt = at, day = DayStamp.today() - back)
    }

    private suspend fun GetAGripDatabase.fill(name: String, days: Int = 0, kg: Double = 40.0, reminders: Boolean = true) {
        val template = routine(name, reminders = reminders)
        routines().upsert(template)
        sessions(template, days).forEach { logs().upsert(it) }
        maxes().upsert(MaxRecordEntity.from(grip = GripSpec(), kg = kg, source = MaxSource.measured, side = Side.both))
    }

    private fun drafts(id: ProfileID) = FinishedSessionDraftStore(File(application.filesDir, id.sessionDraftFileName))

    private fun unsaved(name: String) = FinishedSessionDraft(
        id = UUID.randomUUID(), templateID = null, templateName = name, sessionsPerDayTarget = 2,
        plan = SessionPlan(name = name, sets = listOf(SetPlan(repsPerSide = 1))),
        reps = listOf(RepSummary(grip = GripSpec(), heldSeconds = 10.0, avgKg = 12.0, peakKg = 14.0)),
        startedAt = Instant.now().minusSeconds(600), finishedAt = Instant.now())

    /// Alex, who was on screen when the last run ended. Before anything asks the app for its
    /// settings, which it reads once.
    private fun alexWasTraining(days: Int = 0) = runBlocking {
        val list = ProfileList(extras = listOf(ProfileList.Extra(alex.extra!!, "Alex")), active = alex.extra)
        application.settingsDataStore.edit {
            it[stringPreferencesKey("profiles")] = list.toText()
        }
        val theirs = GetAGripDatabase.open(application, alex.databaseName)
        theirs.fill("Evening", days, kg = 25.0, reminders = false)
        theirs.close()
    }

    private fun launch(
        intent: Intent = Intent(application, MainActivity::class.java),
        restoring: Bundle? = null,
        ready: () -> Boolean = { true },
    ) {
        intent.putExtra("mockDevice", true)
        compose.runOnUiThread {
            val built = Robolectric.buildActivity(MainActivity::class.java, intent)
            controller = if (restoring == null) built.setup().visible()
                else built.create(restoring).start().resume().visible()
            controller.windowFocusChanged(true)
        }
        settle { !application.profiles.isOpening && ready() }
    }

    // MARK: - Driving it

    /// Room answers through the real main looper — see `ProfileSwitchTests`.
    private fun settle(condition: () -> Boolean) {
        compose.waitUntil(5_000) { compose.runOnIdle(condition) }
        compose.waitForIdle()
        opened += application.profiles.active
    }

    private fun settleOn(id: ProfileID) = settle { application.profiles.active.id == id }

    private fun tab(name: String) = compose.onNode(hasText(name) and hasClickAction())
    private fun openMenu() = compose.onNodeWithTag("today.profiles").performClick()
    private fun row(name: String) = compose.onNode(hasText(name) and hasClickAction() and hasAnyAncestor(isPopup()))
    private fun count(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    /// The name dialog, driven through its own window. A text field inside a dialog of the
    /// platform's width keeps the test rule laying it out for ever, so no question may be
    /// asked of the rule while one is open.
    private inner class NameDialog {
        private fun nodes(): List<SemanticsNode> {
            fun below(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::below)
            fun roots(view: View): List<RootForTest> = (view as? RootForTest)?.let(::listOf)
                ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { roots(group.getChildAt(it)) } }.orEmpty()
            return roots(window()).flatMap { below(it.semanticsOwner.rootSemanticsNode) }
        }

        fun window(): View = assertNotNull(ShadowDialog.getLatestDialog().window).decorView

        private fun save() = nodes().single { node ->
            node.config.getOrNull(SemanticsActions.OnClick) != null &&
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Save" }
        }

        fun canSave(): Boolean = compose.runOnUiThread { SemanticsProperties.Disabled !in save().config }

        fun text(): String = compose.runOnUiThread {
            nodes().firstNotNullOf { it.config.getOrNull(SemanticsProperties.EditableText) }.text
        }

        fun type(name: String) {
            compose.runOnUiThread {
                val set = nodes().firstNotNullOf { it.config.getOrNull(SemanticsActions.SetText) }
                assertTrue(assertNotNull(set.action)(AnnotatedString(name)))
            }
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(100)
        }

        fun canType(): Boolean = compose.runOnUiThread {
            nodes().any { SemanticsProperties.EditableText in it.config && it.config.getOrNull(SemanticsProperties.Focused) == true }
        }

        /// What a phone does the moment a dialog is in front.
        fun getTheFocus() = compose.runOnUiThread {
            ReflectionHelpers.callInstanceMethod<Unit>(
                ReflectionHelpers.callInstanceMethod<Any>(window(), "getViewRootImpl"), "windowFocusChanged",
                ClassParameter.from(Boolean::class.javaPrimitiveType!!, true))
        }

        fun tapSave() = compose.runOnUiThread { assertNotNull(save().config[SemanticsActions.OnClick].action)() }
    }

    /// Opens it from the menu, and hands over before the rule next waits.
    private fun nameDialog(from: String): NameDialog {
        openMenu()
        val tap = assertNotNull(row(from).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        compose.runOnUiThread { tap() }
        runUntil { ShadowDialog.getLatestDialog()?.isShowing == true }
        return NameDialog()
    }

    private fun runUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!condition()) {
            assertTrue(System.nanoTime() < deadline)
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(50)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /// Saving closes it; until it has, only the clock and the looper are run.
    private fun NameDialog.save() {
        val dialog = ShadowDialog.getLatestDialog()
        tapSave()
        runUntil { !dialog.isShowing }
        compose.waitForIdle()
    }

    private fun show(id: ProfileID) {
        compose.runOnIdle { application.storeScope.launch { application.profiles.show(id) } }
        settleOn(id)
    }

    /// Robolectric never moves the focus between windows; a phone does, for every sheet,
    /// alert and menu.
    private fun somethingElseHasTheFocus(it: Boolean) {
        compose.runOnUiThread { controller.windowFocusChanged(!it) }
        compose.waitForIdle()
    }

    private fun tapAReminder() {
        compose.runOnUiThread {
            controller.newIntent(Intent(shadowOf(ReminderAlarms.openIntent(application)).savedIntent))
        }
        compose.waitForIdle()
    }

    // MARK: - The menu

    @Test fun somebodyIsAddedRenamedDeletedAndBroughtBack() {
        runBlocking { application.database.fill("Morning", days = 3) }
        launch { application.templates.routines.isNotEmpty() }
        assertEquals(0, count("Me"), "with one person the app says nothing about whose it is")

        openMenu()
        row("Me").assertIsSelected()
        row("Delete").assertDoesNotExist()
        row("Me").performClick()
        nameDialog("Add a profile").run {
            assertFalse(canSave())
            type("  ")
            assertFalse(canSave())
            type("Alex")
            assertTrue(canSave())
            save()
        }
        settle { application.profiles.active.id.extra != null }
        val added = application.profiles.active.id

        compose.onNodeWithText("Alex · ", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Morning").assertDoesNotExist()
        compose.onNodeWithText("set reminders", substring = true).assertDoesNotExist()
        tab("History").performClick()
        compose.onNodeWithText("Alex").assertIsDisplayed()
        tab("Benchmarks").performClick()
        compose.onNodeWithText("Alex").assertIsDisplayed()
        tab("Settings").performClick()
        assertEquals(0, count("Alex"))
        tab("Today").performClick()

        openMenu()
        row("Me").assertIsNotSelected()
        row("Alex").assertIsSelected()
        row("Alex").performClick()
        nameDialog("Rename").run {
            assertEquals("Alex", text())
            type("Alexandra")
            save()
        }
        settle { application.profiles.name(added) == "Alexandra" }
        compose.onNodeWithText("Alexandra · ", substring = true).assertIsDisplayed()

        openMenu()
        row("Delete").performClick()
        assertEquals(added, application.profiles.active.id, "the first tap only opens the way to it")
        row("Me").assertDoesNotExist()
        row("Delete Alexandra").performClick()
        settleOn(ProfileID.own)
        compose.onNodeWithText("Morning").assertExists()
        compose.onNodeWithText("Alexandra deleted").assertIsDisplayed()
        openMenu()
        row("Alexandra").assertDoesNotExist()
        row("Me").performClick()
        compose.onNodeWithText("Undo").performClick()
        settleOn(added)
        compose.onNodeWithText("Alexandra · ", substring = true).assertIsDisplayed()
        assertEquals(0, count("deleted"))
        assertFalse(compose.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty(),
            "and the name asked for when she was added is not asked for again")
    }

    @Test fun yourOwnNameIsInTheMenuAndNowhereElse() {
        launch()
        nameDialog("Rename").run {
            assertEquals("", text(), "a name you never gave is not yours to edit")
            type("Nour")
            save()
        }
        settle { application.profiles.name(ProfileID.own) == "Nour" }
        assertEquals(0, count("Nour"))
        openMenu()
        row("Nour").assertIsSelected()
        row("Delete").assertDoesNotExist()
    }

    @Test fun aNameCanBeTypedAtOnce() {
        launch()
        nameDialog("Add a profile").run {
            assertFalse(canType())
            getTheFocus()
            runUntil { canType() }
        }
    }

    @Test fun deletingFromTheMenuCanBeSteppedBackFrom() {
        alexWasTraining()
        launch()
        openMenu()
        row("Delete").performClick()
        row("Back").performClick()
        row("Alex").performClick()
        compose.waitForIdle()
        assertEquals(alex, application.profiles.active.id)
        assertNull(application.profiles.lastDeleted)
    }

    // MARK: - What it looks like

    @Test fun theNameFitsInLight() = everyScreen("light")

    /// The red step takes as many lines as the name needs.
    @Test @Config(qualifiers = "fr-w360dp-h640dp-notnight-xhdpi")
    fun theRedStepFitsALongNameAtTheLargestText() {
        RuntimeEnvironment.setFontScale(2f)
        alexWasTraining()
        launch()
        val longest = "Maximilian-Alexander"
        compose.runOnIdle { application.storeScope.launch { application.profiles.rename(alex, longest) } }
        settle { application.profiles.name(alex) == longest }
        openMenu()
        row("Supprimer").performClick()
        shot("large-text-fr", "3-menu-delete-long")
        row("Supprimer $longest").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "fr-w360dp-h740dp-night-xhdpi")
    fun theNameFitsInFrenchInTheDark() = everyScreen("dark-fr", "Aujourd'hui", "Historique", "Tests", "Profils",
        "Ajouter un profil", "Supprimer")

    @Test fun theNameFitsAtTheLargestText() {
        RuntimeEnvironment.setFontScale(2f)
        everyScreen("large-text")
    }

    /// What is drawn, windows included, for `build/review`; and the name inside the screen.
    private fun everyScreen(folder: String, vararg words: String) {
        val (today, history, benchmarks) = if (words.isEmpty()) listOf("Today", "History", "Benchmarks") else words.toList()
        val (profiles, add, delete) = if (words.isEmpty()) listOf("Profiles", "Add a profile", "Delete") else words.drop(3)
        alexWasTraining(days = 12)
        runBlocking { application.database.fill("Morning", days = 30) }
        launch { application.templates.routines.isNotEmpty() && application.profiles.active.historyFeed.logs.isNotEmpty() }
        val width = controller.get().window.decorView.width
        fun nameFits() = compose.onAllNodesWithText("Alex", substring = true).fetchSemanticsNodes().let { nodes ->
            assertTrue(nodes.isNotEmpty())
            nodes.forEach { assertTrue(it.boundsInRoot.left >= 0 && it.boundsInRoot.right <= width && !it.boundsInRoot.isEmpty) }
        }
        nameFits()
        shot(folder, "1-today-extra")
        compose.onNodeWithContentDescription(profiles).assertIsDisplayed()
        openMenu()
        shot(folder, "2-menu-extra")
        row(delete).performClick()
        shot(folder, "3-menu-delete")
        row("$delete Alex").performClick()
        settleOn(ProfileID.own)
        shot(folder, "4-deleted")
        compose.runOnIdle { application.storeScope.launch { application.profiles.undoDelete() } }
        settleOn(alex)
        tab(history).performClick()
        nameFits()
        shot(folder, "5-history-extra")
        tab(benchmarks).performClick()
        nameFits()
        shot(folder, "6-benchmarks-extra")
        show(ProfileID.own)
        shot(folder, "7-today-you")
        openMenu()
        row(delete).assertDoesNotExist()
        shot(folder, "8-menu-you")
        row(name(ProfileID.own)).performClick()
        tab(history).performClick()
        shot(folder, "9-history-you")
        tab(today).performClick()
        compose.runOnIdle { application.profiles.problem = Profiles.Problem.couldNotOpen }
        shot(folder, "10-could-not-open")
        compose.runOnIdle { application.profiles.problem = null }
        nameDialog(add).run {
            type("Sam")
            shot(folder, "11-add", window())
        }
    }

    private fun name(id: ProfileID) = application.profiles.name(id)

    private fun shot(folder: String, name: String, dialog: View? = null) =
        compose.picture(controller.get(), "profiles/$folder/$name", dialog)

    // MARK: - Only yours

    @Test fun anExtraHasNothingAboutReminders() {
        alexWasTraining()
        runBlocking { application.database.fill("Morning") }
        launch { application.profiles.active.templates.routines.isNotEmpty() }
        assertEquals(alex, application.profiles.active.id)
        fun remindersOffered(): Boolean {
            compose.runOnIdle { presentation().building = BuilderMode.AddAnother }
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Routine name").performTextInput("New")
            repeat(2) {
                compose.onNode(hasText("Next") and hasClickAction()).performClick()
                compose.waitForIdle()
            }
            val offered = count("Remind me") > 0
            compose.runOnIdle { presentation().building = null }
            compose.waitForIdle()
            return offered
        }
        fun logSaysReminders(): Boolean {
            compose.runOnIdle { presentation().loggingSession = true }
            compose.waitForIdle()
            compose.onNode(hasText("Volume") and hasClickAction()).performClick()
            compose.waitForIdle()
            val said = count("reminders") > 0
            compose.runOnIdle { presentation().loggingSession = false }
            compose.waitForIdle()
            return said
        }
        fun bells() = compose.onAllNodes(hasContentDescription("Next reminder", substring = true)).fetchSemanticsNodes().size
        assertEquals(0, bells())
        assertFalse(remindersOffered())
        assertFalse(logSaysReminders())
        show(ProfileID.own)
        assertEquals(1, bells())
        assertTrue(remindersOffered())
        assertTrue(logSaysReminders())
    }

    /// The screens that take a number or save one cover the tabs, and their names with them.
    @Test fun theNameIsOnEveryScreenThatTakesANumber() {
        alexWasTraining()
        launch()
        fun covers(): List<Int> {
            val up = presentation()
            fun saying(name: String, open: () -> Unit, close: () -> Unit): Int {
                compose.runOnIdle(open)
                compose.waitForIdle()
                return count(name).also {
                    compose.runOnIdle(close)
                    compose.waitForIdle()
                }
            }
            val measured = MeasureRequest(GripSpec(), Side.left)
            return listOf(
                saying("Alex", { up.measuring = measured }, { up.measuring = null }),
                saying("Alex", { up.measuring = measured; up.liveMaxSession(measured).reviewing = true }, { up.measuring = null }),
                saying("Alex", { up.editingMax = MaxEditRequest(GripSpec()) }, { up.editingMax = null }),
                saying("Alex", {
                    val scope = application.storeScope
                    up.criticalForce = CriticalForceTestRequest(GripSpec(), CriticalForceHands.Single(Side.left), scope,
                        newSession = { CriticalForceSession(scope, CueSink { }) })
                }, { up.criticalForce = null }),
            )
        }
        assertEquals(listOf(1, 1, 1, 1), covers())
        show(ProfileID.own)
        assertEquals(listOf(0, 0, 0, 0), covers())
    }

    /// Every way a file leaves History: all of it, one workout, the picture.
    @Test fun aSharedFileSaysWhoseItIs() {
        alexWasTraining(days = 1)
        runBlocking { application.database.fill("Morning", days = 1) }
        launch { application.profiles.active.historyFeed.logs.isNotEmpty() }
        tab("History").performClick()
        val theirs = shareEverything()
        assertEquals(3, theirs.size)
        theirs.forEach { assertTrue("Alex" in it, it) }

        show(ProfileID.own)
        tab("History").performClick()
        settle { application.profiles.own.historyFeed.logs.isNotEmpty() }
        assertEquals(theirs.map { it.replace("-Alex", "") }, shareEverything(), "yours are named as they always were")
    }

    private fun shareEverything(): List<String> {
        fun shared(button: String): String {
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(button) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
            // Nothing is on a screen here, and the picture is what was last drawn.
            compose.runOnUiThread {
                val sheet = assertNotNull(ShadowDialog.getLatestDialog().window).decorView
                sheet.draw(Canvas(Bitmap.createBitmap(sheet.width, sheet.height, Bitmap.Config.ARGB_8888)))
            }
            compose.onNode(hasText(button) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
            var chooser: Intent? = null
            compose.waitUntil(10_000) { shadowOf(application).nextStartedActivity?.also { chooser = it } != null }
            val sent = assertNotNull(assertNotNull(chooser).getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            val name = assertNotNull(sent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)?.lastPathSegment)
            compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
            compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            return name
        }
        compose.onNodeWithContentDescription("Export for analysis").performClick()
        val all = shared("Share CSV")
        compose.onNodeWithContentDescription("Share this five-week calendar").performClick()
        val picture = shared("Share image")
        // The screen itself; the grips on a trend card scroll too.
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasExport)
        val export = compose.onNode(hasExport).fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .single { it.label == "Export workout" }
        compose.runOnUiThread { export.action() }
        return listOf(all, picture, shared("Share CSV"))
    }

    private val hasExport = SemanticsMatcher("can export its workout") { node ->
        node.config.getOrNull(SemanticsActions.CustomActions).orEmpty().any { it.label == "Export workout" }
    }

    private fun presentation() = ViewModelProvider(controller.get())[RootPresentation::class.java]

    // MARK: - Many changes

    /// Back and forth with everything loaded: History and Benchmarks open, a routine just
    /// deleted, and a save under way every time somebody leaves.
    @Test fun twentyChangesLoseNothing() {
        alexWasTraining(days = 40)
        runBlocking {
            application.database.fill("Morning", days = 40)
            application.database.routines().upsert(routine("Max day", 1))
        }
        launch { application.templates.routines.size == 2 }
        val theirs = application.profiles.active
        val yours = application.profiles.own
        tab("Benchmarks").performClick()
        show(ProfileID.own)
        tab("History").performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            application.storeScope.launch { yours.templates.delete(yours.templates.routines.last()) }
        }
        settle { yours.templates.lastDeleted != null }

        repeat(20) { turn ->
            val leaving = application.profiles.active
            val next = if (leaving === yours) theirs else yours
            compose.runOnIdle {
                application.storeScope.launch {
                    leaving.templates.create(RoutineDraft.blank("Saved $turn").copy(
                        plan = SessionPlan(name = "Saved $turn", sets = listOf(SetPlan(repsPerSide = 1)))))
                }
                application.storeScope.launch { application.profiles.show(next.id) }
            }
            settleOn(next.id)
            assertSame(next, application.profiles.active)
            compose.runOnIdle {
                assertTrue("Saved $turn" in leaving.templates.routines.map { it.name }, "saved before anybody else is shown")
            }
            tab(if (next === yours) "History" else "Benchmarks").assertIsSelected()
        }

        compose.runOnIdle { application.storeScope.launch { yours.templates.undoDelete() } }
        settle { yours.templates.lastDeleted == null && yours.templates.routines.any { it.name == "Max day" } }
        runBlocking {
            assertEquals(setOf("Morning", "Max day") + (0 until 20 step 2).map { "Saved $it" },
                yours.database.routines().all().map { it.name }.toSet())
            assertEquals(setOf("Evening") + (1 until 20 step 2).map { "Saved $it" },
                theirs.database.routines().all().map { it.name }.toSet())
            assertEquals(40, yours.database.logs().all().size)
            assertEquals(40, theirs.database.logs().all().size)
        }
        assertEquals(40, yours.historyFeed.logs.size)
        assertEquals(40, theirs.historyFeed.logs.size)
        assertNull(application.profiles.problem)
    }

    // MARK: - A reminder

    @Test fun aReminderWaitsForTheSheetAndLeavesTheTabAlone() {
        alexWasTraining()
        launch { application.profiles.active.templates.routines.isNotEmpty() }
        show(ProfileID.own)
        tab("Settings").performClick()
        show(alex)
        tab("History").performClick()
        compose.runOnIdle { presentation().loggingSession = true }
        somethingElseHasTheFocus(true)
        tapAReminder()
        assertEquals(alex, application.profiles.active.id)
        assertTrue(presentation().loggingSession, "the sheet is still up")

        compose.runOnIdle { presentation().loggingSession = false }
        compose.waitForIdle()
        assertEquals(alex, application.profiles.active.id, "gone, and the menu under it is not")
        somethingElseHasTheFocus(false)
        settleOn(ProfileID.own)
        tab("Settings").assertIsSelected()
        show(alex)
        tab("History").assertIsSelected()
        assertFalse(application.profiles.asksForYou)
    }

    /// A sheet no part of the root knows about: only its window says so.
    @Test fun aReminderWaitsForASheetOfAScreensOwn() {
        alexWasTraining(days = 3)
        launch { application.profiles.active.historyFeed.logs.isNotEmpty() }
        tab("History").performClick()
        compose.onNodeWithContentDescription("Export for analysis").performClick()
        somethingElseHasTheFocus(true)
        tapAReminder()
        assertEquals(alex, application.profiles.active.id)
        compose.onNodeWithContentDescription("Export for analysis").assertExists()
        somethingElseHasTheFocus(false)
        settleOn(ProfileID.own)
    }

    /// Between a sheet that is gone and the builder it opens there is a read, with nothing up.
    @Test fun aReminderDoesNotLoseARoutineOnItsWayToTheBuilder() {
        alexWasTraining()
        val url = assertNotNull(RoutineShare.url(RoutineDraft.blank("Shared").copy(
            plan = SessionPlan(name = "Shared", sets = listOf(SetPlan(repsPerSide = 5))))))
        launch(Intent(Intent.ACTION_VIEW, Uri.parse(url), application, MainActivity::class.java)) {
            count("Shared routine") > 0
        }
        somethingElseHasTheFocus(true)
        tapAReminder()
        val disk = CompletableDeferred<Unit>()
        application.storeScope.launch { application.profiles.active.gateway.write { disk.await() } }
        compose.onNodeWithTag("import.edit").performSemanticsAction(SemanticsActions.OnClick)
        somethingElseHasTheFocus(false)
        assertNull(presentation().building)
        assertEquals(alex, application.profiles.active.id)

        disk.complete(Unit)
        settle { presentation().building != null }
        assertEquals("Shared", assertIs<BuilderMode.Importing>(presentation().building).draft.plan.name)
        assertEquals(alex, application.profiles.active.id)
        compose.runOnIdle { presentation().building = null }
        settleOn(ProfileID.own)
    }

    @Test fun aReminderChangesNothingForYou() {
        launch()
        tab("History").performClick()
        tapAReminder()
        settle { !application.profiles.asksForYou }
        tab("History").assertIsSelected()
        assertEquals(Intent.ACTION_MAIN, controller.get().intent.action, "read once")
    }

    // MARK: - A workout

    /// Alex pulls, the phone turns, a reminder of yours is tapped: the workout stays, it is
    /// saved to Alex, and only then are you on screen.
    @Test fun aRunningWorkoutKeepsWhoeverStartedIt() {
        alexWasTraining()
        launch { application.profiles.active.templates.routines.isNotEmpty() }
        val theirs = application.profiles.active
        val template = theirs.templates.routines.single()
        val clock = FakeClock()
        fun model() = ViewModelProvider(controller.get())[WorkoutViewModel::class.java]
        compose.runOnIdle {
            assertTrue(model().start(template, theirs.sessionDrafts) { scope ->
                RunnerSession(plan = template.plan, routineName = template.name,
                    device = application.deviceStore(useMock = true), timerOnly = true, scope = scope, clock = clock)
            })
        }
        compose.waitForIdle()
        tapAReminder()
        val workout = assertNotNull(model().active)
        // One pull and into the next. Being replaced pauses a session without a gauge.
        compose.runOnIdle { repeat(60) { clock.uptime += 0.1; workout.session.tickNow() } }
        compose.runOnUiThread { controller.recreate() }
        compose.waitForIdle()
        assertSame(workout, model().active)
        assertEquals(alex, application.profiles.active.id)
        assertTrue(application.profiles.asksForYou)
        compose.runOnIdle {
            workout.session.send(RunnerEvent.Abort)
        }
        compose.waitForIdle()
        assertEquals(alex, application.profiles.active.id, "the summary is still the workout")
        compose.onNodeWithText("Save and finish").performClick()
        settleOn(ProfileID.own)
        runBlocking {
            assertEquals(listOf("Evening"), theirs.database.logs().all().map { it.templateName })
            assertEquals(emptyList(), application.database.logs().all())
        }
    }

    // MARK: - What a launch opens on

    /// The app was reclaimed with Alex on screen and a finished workout nobody had saved.
    @Test fun aReclaimedAppComesBackToWhoeverWasTrainingWithTheirUnsavedSession() {
        alexWasTraining()
        assertTrue(drafts(alex).save(unsaved("Evening")))
        launch(restoring = Bundle()) { count("Unsaved session") > 0 }
        assertEquals(alex, application.profiles.active.id)
        compose.onNodeWithText("Save").performClick()
        settle { drafts(alex).load() == null }
        val theirs = application.profiles.active
        runBlocking {
            assertEquals(listOf("Evening"), theirs.database.logs().all().map { it.templateName })
            assertEquals(emptyList(), application.database.logs().all())
        }
    }

    @Test fun aLaunchFromAReminderOpensOnYouAndTheirSessionWaits() {
        alexWasTraining()
        assertTrue(drafts(alex).save(unsaved("Evening")))
        launch(Intent(shadowOf(ReminderAlarms.openIntent(application)).savedIntent))
        assertEquals(ProfileID.own, application.profiles.active.id)
        assertEquals(0, count("Unsaved session"))
        assertNotNull(drafts(alex).load())
        show(alex)
        settle { count("Unsaved session") > 0 }
    }

    /// Reopened from Recents, the task comes back with the reminder that first opened it.
    @Test fun aReminderReplayedFromRecentsIsNotATap() {
        alexWasTraining()
        launch(Intent(shadowOf(ReminderAlarms.openIntent(application)).savedIntent)
            .addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
        assertEquals(alex, application.profiles.active.id)
        assertFalse(application.profiles.asksForYou)
    }

    @Test fun somebodyWhoCannotBeOpenedLeavesYouAndSaysSo() {
        alexWasTraining()
        assertTrue(drafts(alex).save(unsaved("Evening")))
        val file = application.getDatabasePath(alex.databaseName)
        val damaged = ByteArray(8_192) { 7 }
        file.writeBytes(damaged)
        launch { application.profiles.problem != null }
        assertEquals(ProfileID.own, application.profiles.active.id)
        compose.onNodeWithText("Couldn't open this profile").assertIsDisplayed()
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithText("Couldn't open this profile").assertDoesNotExist()
        assertEquals(0, count("Unsaved session"))
        assertTrue(damaged.contentEquals(file.readBytes()))
        assertNotNull(drafts(alex).load())
        assertEquals(alex.extra, application.settings.profileList.active)

        // Chosen again, it is said again, and you stay.
        openMenu()
        row("Alex").performClick()
        settle { application.profiles.problem != null }
        assertEquals(ProfileID.own, application.profiles.active.id)
    }

    /// A shared routine that launched the app while Alex was being read is Alex's.
    @Test fun aLinkThatLaunchesTheAppGoesToWhoeverItOpensOn() {
        alexWasTraining()
        val url = assertNotNull(RoutineShare.url(RoutineDraft.blank("Shared").copy(
            plan = SessionPlan(name = "Shared", sets = listOf(SetPlan(repsPerSide = 5))))))
        launch(Intent(Intent.ACTION_VIEW, Uri.parse(url), application, MainActivity::class.java)) {
            count("Shared routine") > 0
        }
        assertEquals(alex, application.profiles.active.id)
        assertNull(application.templates.pendingImport)
    }
}
