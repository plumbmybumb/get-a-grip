// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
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
import run.nuri.getagrip.GetAGripApplication
import run.nuri.getagrip.MainActivity
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.data.SessionTemplateEntity
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.engine.RepSummary
import run.nuri.getagrip.engine.RoutineDraft
import run.nuri.getagrip.engine.RoutineShare
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.runner.FinishedSessionDraft
import run.nuri.getagrip.runner.FinishedSessionDraftStore
import run.nuri.getagrip.runner.WorkoutViewModel
import run.nuri.getagrip.store.ProfileID
import run.nuri.getagrip.store.ProfileList
import run.nuri.getagrip.store.ProfileWorld
import run.nuri.getagrip.store.PlayStoreListing
import run.nuri.getagrip.store.ReminderAlarms
import run.nuri.getagrip.store.WhatsNew
import run.nuri.getagrip.store.settingsDataStore
import run.nuri.getagrip.ui.builder.BuilderMode
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The news over the real app: after an update, on Today, and only once nothing else is up or
 * waiting. No debug extras, or it would stay away: the database an earlier version left is
 * what brings it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-notnight-xhdpi", application = GetAGripApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WhatsNewFlowTests {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var application: GetAGripApplication
    private lateinit var controller: ActivityController<MainActivity>
    private val alex = ProfileID(UUID.fromString("11111111-2222-3333-4444-555555555555"))
    private val opened = mutableSetOf<ProfileWorld>()

    @Before fun findTheApp() {
        application = ApplicationProvider.getApplicationContext()
        shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // One settings file for the whole test process. Before the app reads it, which it does once.
        runBlocking { application.settingsDataStore.edit { it.clear() } }
    }

    @After fun closeActualApp() {
        if (::controller.isInitialized) compose.runOnUiThread { controller.pause().stop().destroy() }
        opened += application.profiles.own
        application.gaugeScope.cancel()
        application.storeScope.cancel()
        opened.forEach { it.database.close() }
        runBlocking { application.settingsDataStore.edit { it.clear() } }
    }

    // MARK: - What an earlier version left

    private fun anEarlierVersionWasHere(id: ProfileID = ProfileID.own, name: String = "Morning") = runBlocking {
        val database = GetAGripDatabase.open(application, id.databaseName)
        database.routines().upsert(SessionTemplateEntity.from(RoutineDraft.blank(name).copy(
            remindersEnabled = false,
            plan = SessionPlan(name = name, sets = listOf(SetPlan(repsPerSide = 3)))), 0))
        database.close()
    }

    private fun aSessionWasLeftUnsaved() = assertTrue(
        FinishedSessionDraftStore(File(application.filesDir, ProfileID.own.sessionDraftFileName)).save(FinishedSessionDraft(
            id = UUID.randomUUID(), templateID = null, templateName = "Morning", sessionsPerDayTarget = 2,
            plan = SessionPlan(name = "Morning", sets = listOf(SetPlan(repsPerSide = 1))),
            reps = listOf(RepSummary(grip = GripSpec(), heldSeconds = 10.0, avgKg = 12.0, peakKg = 14.0)),
            startedAt = Instant.now().minusSeconds(600), finishedAt = Instant.now())))

    // MARK: - Driving it

    private fun intent() = Intent(application, MainActivity::class.java)

    private fun linkIntent(): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(assertNotNull(RoutineShare.url(
        RoutineDraft.blank("From a friend").copy(
            plan = SessionPlan(name = "From a friend", sets = listOf(SetPlan(repsPerSide = 5))))))),
        application, MainActivity::class.java)

    /// Without the focus, something is over the app from the first frame.
    private fun launch(intent: Intent = intent(), hasFocus: Boolean = true) {
        compose.runOnUiThread {
            controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup().visible()
            controller.windowFocusChanged(hasFocus)
        }
        settle { !application.profiles.isOpening && application.profiles.active.templates.routines.isNotEmpty() }
    }

    /// Room answers through the real main looper — see `ProfileSwitchTests`.
    private fun settle(condition: () -> Boolean) {
        compose.waitUntil(5_000) { compose.runOnIdle(condition) }
        compose.waitForIdle()
        opened += application.profiles.active
    }

    /// Longer than it ever waits once nothing is in its way.
    private fun aMomentPasses() {
        repeat(5) {
            compose.mainClock.advanceTimeBy(300)
            Thread.sleep(20)
            compose.waitForIdle()
        }
    }

    private fun isUp(): Boolean = compose.onAllNodesWithTag("whatsNew.continue").fetchSemanticsNodes().isNotEmpty()

    private fun assertItComes() {
        compose.waitUntil(5_000) { isUp() }
        compose.waitForIdle()
        assertFalse(application.whatsNew.isDue, "seen as soon as it is up")
        assertEquals(WhatsNew.CURRENT, application.settings.whatsNewShown)
    }

    private fun assertItStaysAway() {
        aMomentPasses()
        assertFalse(isUp())
    }

    private fun close() {
        compose.onNodeWithTag("whatsNew.continue").performClick()
        compose.waitUntil(5_000) { !isUp() }
        compose.waitForIdle()
    }

    /// Robolectric never moves the focus between windows; a phone does, for every sheet,
    /// alert, menu and permission question.
    private fun somethingElseHasTheFocus(it: Boolean) {
        compose.runOnUiThread { controller.windowFocusChanged(!it) }
        compose.waitForIdle()
    }

    private fun tab(name: String) = compose.onNode(hasText(L10n.tr(name)) and hasClickAction())

    // MARK: - Who sees it

    @Test fun anUpdateShowsItOnce() {
        anEarlierVersionWasHere()
        launch()
        assertItComes()
        compose.onNodeWithText("Your own exercises").assertIsDisplayed()
        close()
        assertItStaysAway()
        tab("History").performClick()
        tab("Today").performClick()
        assertItStaysAway()
    }

    @Test fun aNewInstallDoesNot() {
        runBlocking { application.database.routines().upsert(SessionTemplateEntity.from(
            RoutineDraft.blank("Morning").copy(remindersEnabled = false,
                plan = SessionPlan(name = "Morning", sets = listOf(SetPlan(repsPerSide = 3)))), 0)) }
        launch()
        assertItStaysAway()
        assertEquals(WhatsNew.CURRENT, application.settings.whatsNewShown)
    }

    @Test fun aMockedRunDoesNot() {
        anEarlierVersionWasHere()
        launch(intent().putExtra("mockDevice", true))
        assertItStaysAway()
        assertNull(application.settings.whatsNewShown, "and has not used it up")
    }

    @Test fun oneExtraShowsItOnPurpose() {
        anEarlierVersionWasHere()
        launch(intent().putExtra("mockDevice", true).putExtra("whatsNew", true))
        assertItComes()
    }

    // MARK: - What goes first

    @Test fun anUnsavedSessionGoesFirst() {
        anEarlierVersionWasHere()
        aSessionWasLeftUnsaved()
        launch()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Unsaved session from", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertItStaysAway()
        compose.onNodeWithText("Discard").performClick()
        assertItComes()
    }

    @Test fun aSharedRoutineThatOpenedTheAppGoesFirst() {
        anEarlierVersionWasHere()
        launch(linkIntent(), hasFocus = false)
        compose.onNodeWithText("Shared routine").assertIsDisplayed()
        assertItStaysAway()
        compose.onNodeWithText("Not now").performClick()
        somethingElseHasTheFocus(false)
        assertItComes()
    }

    /// A routine that arrives while it is up waits, and is there once it has been closed.
    @Test fun aSharedRoutineThatArrivesWaitsUntilItIsClosed() {
        anEarlierVersionWasHere()
        launch()
        assertItComes()
        compose.runOnUiThread { controller.newIntent(linkIntent()) }
        aMomentPasses()
        assertTrue(isUp())
        compose.onNodeWithText("Shared routine").assertDoesNotExist()
        compose.runOnIdle { assertNotNull(application.templates.pendingImport) }
        close()
        compose.onNodeWithText("Shared routine").assertIsDisplayed()
        assertFalse(isUp())
    }

    /// Opened from a reminder with somebody else on screen: their app is put away first, and
    /// the news comes over yours.
    @Test fun aReminderTapGoesFirst() {
        anEarlierVersionWasHere()
        anEarlierVersionWasHere(alex, "Evening")
        runBlocking { application.settingsDataStore.edit {
            it[stringPreferencesKey("profiles")] =
                ProfileList(extras = listOf(ProfileList.Extra(alex.extra!!, "Alex")), active = alex.extra).toText()
        } }
        launch(hasFocus = false)
        assertEquals(alex, application.profiles.active.id)
        compose.runOnUiThread {
            controller.newIntent(Intent(shadowOf(ReminderAlarms.openIntent(application)).savedIntent))
        }
        assertItStaysAway()
        somethingElseHasTheFocus(false)
        settle { application.profiles.active.id == ProfileID.own }
        assertItComes()
        close()
        // One for the device: nobody else is told again.
        compose.runOnIdle { application.storeScope.launch { application.profiles.show(alex) } }
        settle { application.profiles.active.id == alex }
        assertItStaysAway()
        assertEquals(WhatsNew.CURRENT, application.settings.whatsNewShown)
    }

    @Test fun aPermissionQuestionOrAnyOtherWindowGoesFirst() {
        anEarlierVersionWasHere()
        launch(hasFocus = false)
        assertItStaysAway()
        somethingElseHasTheFocus(false)
        assertItComes()
    }

    @Test fun itWaitsForToday() {
        anEarlierVersionWasHere()
        launch(hasFocus = false)
        tab("Settings").performClick()
        somethingElseHasTheFocus(false)
        assertItStaysAway()
        val presentation = ViewModelProvider(controller.get())[RootPresentation::class.java]
        compose.runOnIdle { presentation.building = BuilderMode.AddAnother }
        assertItStaysAway()
        compose.runOnIdle { presentation.building = null }
        tab("Today").performClick()
        assertItComes()
    }

    /// A finger that was already down on Start when it came up, lifted a moment later.
    @Test fun aSessionStartedUnderItRunsWithNothingOverIt() {
        anEarlierVersionWasHere()
        launch()
        assertItComes()
        compose.onNodeWithText("Start without a gauge").performClick()
        compose.waitForIdle()
        val workouts = ViewModelProvider(controller.get())[WorkoutViewModel::class.java]
        val workout = assertNotNull(compose.runOnIdle { workouts.active })
        assertFalse(isUp())
        compose.runOnIdle { workouts.finish(workout) }
        compose.waitUntil(5_000) { isUp() }
        close()
        assertItStaysAway()
    }

    // MARK: - Once, however the phone is turned

    @Test fun backClosesIt() {
        anEarlierVersionWasHere()
        launch()
        assertItComes()
        compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
        compose.waitUntil(5_000) { !isUp() }
        assertItStaysAway()
        assertFalse(controller.get().isFinishing)
    }

    /// The Play listing opens over the app, and the news is still there on the way back.
    @Test fun askingForAReviewOpensThePlayListingAndLeavesItUp() {
        anEarlierVersionWasHere()
        launch()
        assertItComes()
        while (shadowOf(application).nextStartedActivity != null) Unit
        compose.onNodeWithText(L10n.tr("If you're enjoying it, please leave a review so other climbers can find it."))
            .performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(PlayStoreListing.marketUri(application.packageName), shadowOf(application).nextStartedActivity?.dataString)
        compose.onNodeWithTag("whatsNew.continue").assertIsDisplayed()
    }

    @Test fun turningThePhoneNeitherLosesItNorBringsItBack() {
        anEarlierVersionWasHere()
        launch()
        assertItComes()
        fun turn() {
            compose.runOnUiThread { controller.recreate(); controller.windowFocusChanged(true) }
            compose.waitForIdle()
        }
        turn()
        assertTrue(isUp())
        close()
        turn()
        assertItStaysAway()
    }

    // MARK: - Every line

    @Test fun everyLineIsWholeOnASmallPhone() = everySize("light")

    @Config(qualifiers = "w360dp-h640dp-night-xhdpi")
    @Test fun everyLineIsWholeInTheDark() = everySize("dark")

    @Config(qualifiers = "fr-rFR-w360dp-h640dp-notnight-xhdpi")
    @Test fun everyLineIsWholeInFrench() = everySize("french")

    @Config(qualifiers = "w640dp-h360dp-land-notnight-xhdpi")
    @Test fun everyLineIsWholeSideways() = everySize("sideways")

    @Config(qualifiers = "w800dp-h1280dp-notnight-mdpi")
    @Test fun everyLineIsWholeOnATablet() = everySize("tablet", scales = listOf(1f))

    private fun everySize(name: String, scales: List<Float> = listOf(1f, 2f)) {
        anEarlierVersionWasHere()
        scales.forEachIndexed { index, scale ->
            RuntimeEnvironment.setFontScale(scale)
            if (index == 0) {
                launch()
                assertItComes()
            } else {
                compose.runOnUiThread { controller.recreate(); controller.windowFocusChanged(true) }
                compose.waitForIdle()
            }
            val picture = "android-$name" + if (scale > 1f) "-largest" else ""
            compose.onNodeWithText(L10n.tr("BIG UPDATE! :D")).performScrollTo()
            shot(picture)
            for (key in EVERY_LINE) assertWhole(L10n.tr(key), key == EVERY_LINE.last(), scale)
            if (scale > 1f) shot("$picture-end")
            // Never pushed off, whatever has been scrolled.
            compose.onNodeWithTag("whatsNew.continue").assertIsDisplayed()
        }
    }

    private fun assertWhole(line: String, isLast: Boolean, scale: Float) {
        val text = compose.onNodeWithText(line, useUnmergedTree = true)
        text.performScrollTo().assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(assertNotNull(text.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action)(layouts))
        val layout = layouts.single()
        val size = text.fetchSemanticsNode().size
        assertEquals(line.length, layout.getLineEnd(layout.lineCount - 1), "$line at $scale")
        for (index in 0 until layout.lineCount) {
            assertTrue(layout.getLineRight(index) - layout.getLineLeft(index) <= size.width + 1f, "$line at $scale")
            assertTrue(layout.getLineBottom(index) <= size.height + 1f, "$line at $scale")
        }
        if (isLast) {
            val button = compose.onNodeWithTag("whatsNew.continue").fetchSemanticsNode().boundsInRoot
            assertTrue(text.fetchSemanticsNode().boundsInRoot.bottom <= button.top, "$line is under the button at $scale")
        }
    }

    /// The screen with every window over it, each where the phone puts it.
    private fun shot(name: String) {
        compose.waitForIdle()
        val decor = controller.get().window.decorView
        val picture = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        val windows = compose.onAllNodes(isRoot()).fetchSemanticsNodes()
            .map { (it.root as ViewRootForTest).view.rootView }.filter { it !== decor }
        compose.runOnUiThread {
            decor.draw(canvas)
            windows.forEach { window ->
                val at = IntArray(2).also(window::getLocationOnScreen)
                canvas.save()
                canvas.translate(at[0].toFloat(), at[1].toFloat())
                window.draw(canvas)
                canvas.restore()
            }
        }
        val file = File("../../build/review/whats-new/$name.png").canonicalFile
        file.parentFile!!.mkdirs()
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        val EVERY_LINE = listOf(
            "BIG UPDATE! :D",
            "Thanks for submitting your requests! Hope this makes it even better for you.",
            "Rest per hand", "Each hand rests on its own timer. Edit a routine and tap Rest between pulls.",
            "Profiles", "Train and test other people, each with their own history.",
            "Your own exercises", "Wrists, biceps, anything. Tap Other exercise… when you pick a grip.",
            "Backup", "Move your training to another device, from Settings.",
            "Set breaks now include the get-ready countdown.",
            "If you're enjoying it, please leave a review so other climbers can find it.",
        )
    }
}
