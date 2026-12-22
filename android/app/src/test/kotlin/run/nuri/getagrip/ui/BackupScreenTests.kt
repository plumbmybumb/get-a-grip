// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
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
import org.robolectric.shadows.ShadowActivity.IntentForResult
import org.robolectric.shadows.ShadowDialog
import run.nuri.getagrip.GetAGripApplication
import run.nuri.getagrip.MainActivity
import run.nuri.getagrip.data.WorkoutLogEntity
import run.nuri.getagrip.engine.BackupReader
import run.nuri.getagrip.store.BackupExport
import run.nuri.getagrip.store.BackupImport
import run.nuri.getagrip.store.ProfileID
import run.nuri.getagrip.store.ProfileList
import run.nuri.getagrip.store.ProfileWorld
import run.nuri.getagrip.store.ReminderAlarms
import run.nuri.getagrip.store.settingsDataStore
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CountDownLatch
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The two rows in Settings with the system's own screens answered for: what they ask it for,
 * and what becomes of what it says. `BackupTransferTests` has what happens to the data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-notnight-xhdpi", application = GetAGripApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackupScreenTests {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var application: GetAGripApplication
    private lateinit var controller: ActivityController<MainActivity>
    private val alex = ProfileID(UUID.fromString("11111111-2222-3333-4444-555555555555"))
    private val opened = mutableSetOf<ProfileWorld>()

    /// Of somebody called Zoé: two routines, two workouts, two maxes, one test.
    private val sample = File("../../Fixtures/backup/sample.jsonl").readText()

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

    // MARK: - Driving it

    private fun launch(settings: String = "Settings") {
        val intent = Intent(application, MainActivity::class.java).putExtra("mockDevice", true)
        compose.runOnUiThread {
            controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup().visible()
            controller.windowFocusChanged(true)
        }
        settle { !application.profiles.isOpening }
        compose.onNode(hasText(settings) and hasClickAction()).performClick()
    }

    /// Alex, on screen since the last run. Before anything asks the app for its settings.
    private fun alexIsTraining() = runBlocking<Unit> {
        val list = ProfileList(extras = listOf(ProfileList.Extra(alex.extra!!, "Alex")), active = alex.extra)
        application.settingsDataStore.edit { it[stringPreferencesKey("profiles")] = list.toText() }
    }

    private fun settle(condition: () -> Boolean) {
        compose.waitUntil(10_000) { compose.runOnIdle(condition) }
        compose.waitForIdle()
        opened += application.profiles.active
    }

    private fun picked(name: String, text: String): Uri =
        Uri.fromFile(File(application.cacheDir, name).apply { writeText(text) })

    /// Clear of the tab bar, which floats over the foot of the page.
    private fun reach(row: String): SemanticsNodeInteraction {
        val bounds = compose.onNodeWithTag(row).performScrollTo().fetchSemanticsNode().boundsInRoot
        compose.onNode(hasScrollAction() and hasAnyDescendant(hasTestTag(row)))
            .performSemanticsAction(SemanticsActions.ScrollBy) {
                it(0f, bounds.center.y - controller.get().window.decorView.height / 2f)
            }
        compose.waitForIdle()
        return compose.onNodeWithTag(row)
    }

    /// The system's screen, asked for and not yet answered.
    private fun ask(row: String): IntentForResult {
        reach(row).performClick()
        compose.waitForIdle()
        return assertNotNull(shadowOf(controller.get()).nextStartedActivityForResult)
    }

    private fun IntentForResult.answer(file: Uri?) {
        compose.runOnUiThread {
            shadowOf(controller.get()).receiveResult(intent,
                if (file == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, file?.let { Intent().setData(it) })
        }
        compose.waitForIdle()
    }

    private fun presentation() = ViewModelProvider(controller.get())[RootPresentation::class.java]
    private fun importing() = presentation().importing

    /// Picks a backup, and waits until it was read.
    private fun open(text: String) {
        ask("backup.import").answer(picked("backup.jsonl", text))
        settle { importing()?.step != BackupImport.Step.Reading }
    }

    private fun button(name: String): SemanticsNodeInteraction = compose.onNode(hasText(name) and hasClickAction())

    /// A sheet's buttons can be below what this small window has of it.
    private fun tap(name: String) {
        button(name).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private fun workouts(of: ProfileWorld): List<WorkoutLogEntity> = runBlocking { of.database.logs().all() }

    /// The database is busy until the answer is completed.
    private fun holdTheDatabase(): CompletableDeferred<Unit> {
        val disk = CompletableDeferred<Unit>()
        application.storeScope.launch { application.profiles.active.gateway.write { disk.await() } }
        return disk
    }

    private fun tapAReminder() {
        compose.runOnUiThread { controller.newIntent(Intent(shadowOf(ReminderAlarms.openIntent(application)).savedIntent)) }
        compose.waitForIdle()
    }

    // MARK: - Out

    @Test fun aBackupIsSavedWhereTheSystemSays() {
        launch()
        // Still being typed.
        compose.onNode(hasSetTextAction()).performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performTextInput("71")
        assertNull(application.settings.bodyWeightKg)

        val asked = ask("backup.export")
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, asked.intent.action)
        assertEquals("get-a-grip-backup-${LocalDate.now()}.jsonl", asked.intent.getStringExtra(Intent.EXTRA_TITLE))
        compose.onNodeWithTag("backup.export").performClick()
        compose.onNodeWithTag("backup.import").performClick()
        compose.waitForIdle()
        assertNull(shadowOf(controller.get()).nextStartedActivityForResult, "one is on its way up")

        val disk = holdTheDatabase()
        val file = File(application.cacheDir, "mine.jsonl")
        asked.answer(Uri.fromFile(file))
        compose.onNodeWithTag("backup.export").assertIsNotEnabled().assert(hasStateDescription("Preparing export…"))
        disk.complete(Unit)
        settle { presentation().exporting?.step != BackupExport.Step.Writing }
        assertEquals(71.0, BackupReader(file.inputStream(), Instant.now()).header.bodyMassKg)
        settle { presentation().exporting?.step == BackupExport.Step.Over }
        compose.onNodeWithTag("backup.export").assertIsEnabled()

        ask("backup.export").answer(null)
        assertEquals(BackupExport.Step.Over, presentation().exporting?.step, "nothing was picked, nothing happens")
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, ask("backup.export").intent.action, "and it can be asked for again")
    }

    @Test fun anExtrasBackupSaysWhoseItIs() {
        alexIsTraining()
        launch()
        assertEquals(alex, application.profiles.active.id)
        val asked = ask("backup.export")
        assertEquals("get-a-grip-Alex-backup-${LocalDate.now()}.jsonl", asked.intent.getStringExtra(Intent.EXTRA_TITLE))
        val file = File(application.cacheDir, "theirs.jsonl")
        asked.answer(Uri.fromFile(file))
        settle { presentation().exporting?.step != BackupExport.Step.Writing }
        assertEquals("Alex", BackupReader(file.inputStream(), Instant.now()).header.profileName)
    }

    @Test fun anExportThatFailsSaysSoOnAnyTab() {
        launch()
        val disk = holdTheDatabase()
        ask("backup.export").answer(Uri.fromFile(application.cacheDir))
        button("History").performClick()
        disk.complete(Unit)
        settle { presentation().exporting?.step == BackupExport.Step.Failed }
        compose.onNodeWithText("Couldn't save. Try again.").assertIsDisplayed()
        tap("OK")
        compose.onNodeWithText("Couldn't save. Try again.").assertDoesNotExist()
    }

    /// Nobody is switched by a tap on a reminder while a file is being written.
    @Test fun aReminderWaitsForAnExport() {
        alexIsTraining()
        launch()
        val disk = holdTheDatabase()
        ask("backup.export").answer(Uri.fromFile(File(application.cacheDir, "theirs.jsonl")))
        tapAReminder()
        assertEquals(alex, application.profiles.active.id)
        disk.complete(Unit)
        settle { application.profiles.active.id == ProfileID.own }
    }

    // MARK: - In

    @Test fun aBackupIsLookedAtConfirmedAndCounted() {
        launch()
        compose.onNodeWithText("One file per profile.").assertDoesNotExist()
        val asked = ask("backup.import")
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, asked.intent.action)
        assertEquals("*/*", asked.intent.type)
        asked.answer(picked("backup.jsonl", sample))
        settle { importing()?.step == BackupImport.Step.Ready }
        compose.onNodeWithText("Backup of Zoé", substring = true).assertExists()
        compose.onNodeWithTag("backup.counts").assertTextEquals("Routines: 2 · Workouts: 2 · Maxes: 2 · Tests: 1")
        listOf("Skipped", "Reminders", "Updates", "From a newer").forEach {
            compose.onNodeWithText(it, substring = true).assertDoesNotExist()
        }
        assertEquals(emptyList(), workouts(application.profiles.own), "nothing before the confirm tap")

        tap("Import")
        settle { importing()?.step is BackupImport.Step.Done }
        compose.onNodeWithTag("backup.counts").assertTextEquals("Routines: 2 · Workouts: 2 · Maxes: 2 · Tests: 1")
        compose.onNodeWithText("Already here", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Skipped", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Reminders are off for the new routines.").assertExists()
        tap("Done")
        assertNull(importing())
        settle { application.profiles.own.historyFeed.logs.size == 2 }

        open(sample)
        tap("Import")
        settle { importing()?.step is BackupImport.Step.Done }
        compose.onNodeWithTag("backup.counts").assertTextEquals("Routines: 0 · Workouts: 0 · Maxes: 0 · Tests: 0")
        compose.onNodeWithText("Already here: 7").assertExists()
        compose.onNodeWithText("Reminders", substring = true).assertDoesNotExist()
    }

    /// Whose data it is, and who a backup would go to, are said once there is somebody to mix
    /// up with.
    @Test fun withTwoPeopleTheCardAndTheButtonSayWho() {
        alexIsTraining()
        launch()
        // Over the body weight and over the data.
        compose.onAllNodesWithText("ALEX").assertCountEquals(2)
        compose.onNodeWithText("YOUR DATA").assertDoesNotExist()
        compose.onNodeWithText("One file per profile.").assertExists()
        open(sample)
        button("Import").assertDoesNotExist()
        tap("Import into Alex")
        settle { importing()?.step is BackupImport.Step.Done }
        compose.onNodeWithText("Reminders", substring = true).assertDoesNotExist()
        tap("Done")

        compose.runOnIdle { application.storeScope.launch { application.profiles.show(ProfileID.own) } }
        settle { application.profiles.active.id == ProfileID.own }
        button("Settings").performClick()
        compose.onNodeWithText("YOUR DATA").assertExists()
        compose.onNodeWithText("ALEX").assertDoesNotExist()
        open(sample)
        button("Import into my profile").assertExists()
    }

    /// Yours are as you left them; only what is new came in without its reminders.
    @Test fun aRoutineThatWasOnlyUpdatedSaysNothingAboutReminders() {
        launch()
        open(sample)
        tap("Import")
        settle { importing()?.step is BackupImport.Step.Done }
        tap("Done")
        open(sample.lines().joinToString("\n") { line ->
            if ("\"type\":\"routine\"" !in line) line
            else line.replace(Regex("\"updatedAt\":\\d+"), "\"updatedAt\":${Instant.now().toEpochMilli() - 1_000}")
        })
        compose.onNodeWithText("Updates routines you have: 2").assertExists()
        tap("Import")
        settle { importing()?.step is BackupImport.Step.Done }
        compose.onNodeWithText("Updates", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("backup.counts").assertTextEquals("Routines: 2 · Workouts: 0 · Maxes: 0 · Tests: 0")
        compose.onNodeWithText("Already here: 5").assertExists()
        compose.onNodeWithText("Reminders", substring = true).assertDoesNotExist()
    }

    /// It can be read, and what this version has no place for stays behind.
    @Test fun aBackupFromANewerAppSaysToUpdateFirst() {
        launch()
        open(sample.replaceFirst("\"version\":1", "\"version\":1,\"mood\":\"good\""))
        compose.onNodeWithText("From a newer Get a Grip. Update the app first to keep everything.").assertExists()
        button("Import").assertExists()
    }

    /// Each holds everything about somebody. The one this run makes is not among them.
    @Test fun copiesFromAKilledRunAreGoneAtLaunch() {
        val left = listOf("backup-import", "backup-export").map { folder ->
            File(application.cacheDir, "$folder/left").apply {
                parentFile!!.mkdirs()
                writeText(sample)
                setLastModified(System.currentTimeMillis() - 60_000)
            }
        }
        launch()
        settle { left.none { it.exists() } }
        open(sample)
        tap("Import")
        settle { importing()?.step is BackupImport.Step.Done }
        assertEquals(2, workouts(application.profiles.own).size)
    }

    @Test fun cancelStoresNothingAndRefusedSaysWhy() {
        launch()
        open(sample)
        tap("Cancel")
        assertNull(importing())
        button("Import").assertDoesNotExist()
        open(sample)
        compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
        compose.waitForIdle()
        assertNull(importing(), "Back is Cancel")

        open(sample.replaceFirst("\"version\":1", "\"version\":2"))
        compose.onNodeWithText("This backup needs a newer Get a Grip. Update the app to import it.").assertExists()
        tap("Close")
        open(sample.dropLast(20))
        compose.onNodeWithText("Couldn't read this backup. Nothing was changed.").assertExists()
        tap("Close")
        assertNull(importing())
        assertEquals(emptyList(), workouts(application.profiles.own))
    }

    /// The phone turns with the question up: it is still up, about the same file.
    @Test fun aBackupIsStillThereAfterTheScreenTurns() {
        launch()
        open(sample)
        val backup = importing()
        compose.runOnUiThread { controller.recreate() }
        compose.waitForIdle()
        assertEquals(backup, importing())
        tap("Import")
        settle { backup?.step is BackupImport.Step.Done }
        assertEquals(2, workouts(application.profiles.own).size)
    }

    /// From the confirm tap on there is no way out of the sheet, and nobody is switched.
    @Test fun nothingInterruptsAnImport() {
        alexIsTraining()
        launch()
        open(sample)
        val disk = holdTheDatabase()
        tap("Import into Alex")
        assertEquals(BackupImport.Step.Writing, importing()?.step)
        button("Cancel").assertIsNotEnabled()
        compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
        compose.onNode(hasText("Import a backup") and hasAnyAncestor(isDialog())).performTouchInput { swipeDown(endY = 2_000f) }
        compose.onNodeWithContentDescription("Close sheet").performClick()
        compose.waitForIdle()
        tapAReminder()
        compose.runOnUiThread { controller.recreate() }
        compose.waitForIdle()
        assertEquals(BackupImport.Step.Writing, importing()?.step)
        compose.onNode(isDialog()).assertExists()
        assertEquals(alex, application.profiles.active.id)

        disk.complete(Unit)
        settle { importing()?.step is BackupImport.Step.Done }
        assertEquals(alex, application.profiles.active.id, "until it was read")
        tap("Done")
        settle { application.profiles.active.id == ProfileID.own }
        assertEquals(2, workouts(opened.single { it.id == alex }).size)
        assertEquals(emptyList(), workouts(application.profiles.own))
    }

    /// Closed, and confirmed while it is still sliding away: closed is what counts. Writing now
    /// would happen with nothing on screen to say so.
    @Test fun aSheetOnItsWayOutCannotBeConfirmed() {
        launch()
        val leaving = listOf<() -> Unit>(
            { compose.onNodeWithContentDescription("Close sheet").performClick() },
            { compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() } },
        )
        for (leave in leaving) {
            open(sample)
            val backup = assertNotNull(importing())
            compose.mainClock.autoAdvance = false
            leave()
            compose.mainClock.advanceTimeBy(64)
            assertEquals(backup, importing(), "still on its way")
            button("Import").performSemanticsAction(SemanticsActions.OnClick)
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            assertEquals(BackupImport.Step.Ready, backup.step)
            assertNull(importing())
            compose.onNode(isDialog()).assertDoesNotExist()
        }
        assertEquals(emptyList(), workouts(application.profiles.own))
    }

    /// The system's screen is up for as long as somebody looks for a file, and the phone can
    /// turn under it.
    @Test fun aFilePickedAfterTheScreenTurnedStillArrives() {
        launch()
        val asked = ask("backup.import")
        compose.runOnUiThread { controller.recreate() }
        compose.waitForIdle()
        compose.runOnUiThread {
            Activity::class.java.getDeclaredMethod("onActivityResult", Int::class.java, Int::class.java, Intent::class.java)
                .apply { isAccessible = true }
                .invoke(controller.get(), asked.requestCode, Activity.RESULT_OK, Intent().setData(picked("backup.jsonl", sample)))
        }
        settle { importing()?.step == BackupImport.Step.Ready }
        tap("Import")
        settle { importing()?.step is BackupImport.Step.Done }
        assertEquals(2, workouts(application.profiles.own).size)
    }

    // MARK: - What it looks like

    @Test fun itFitsInLight() = everyScreen("light", "Settings", "Import", "Import into %s", "Cancel")

    @Test @Config(qualifiers = "fr-w360dp-h740dp-night-xhdpi")
    fun itFitsInFrenchInTheDark() = everyScreen("dark-fr", "Réglages", "Importer", "Importer dans %s", "Annuler")

    @Test fun itFitsAtTheLargestText() {
        RuntimeEnvironment.setFontScale(2f)
        everyScreen("large-text", "Settings", "Import", "Import into %s", "Cancel")
    }

    private fun everyScreen(folder: String, settings: String, confirm: String, into: String, cancel: String) {
        fun shot(name: String) = compose.picture(controller.get(), "backup/$folder/$name")
        launch(settings)
        reach("backup.import")
        compose.onNodeWithTag("backup.export").assertIsDisplayed()
        shot("1-card")
        val slow = CountDownLatch(1)
        val cloud = Uri.parse("content://cloud/1")
        shadowOf(application.contentResolver).registerInputStreamSupplier(cloud) {
            slow.await()
            sample.byteInputStream()
        }
        ask("backup.import").answer(cloud)
        button(cancel).assertIsEnabled()
        shot("0-reading")
        slow.countDown()
        settle { importing()?.step == BackupImport.Step.Ready }
        button(confirm).assertIsWhole()
        button(cancel).assertIsWhole()
        shot("2-ready")
        val disk = holdTheDatabase()
        tap(confirm)
        shot("3-writing")
        disk.complete(Unit)
        settle { importing()?.step is BackupImport.Step.Done }
        shot("4-done")
        compose.runOnIdle { presentation().importing = null }

        // Never renamed, one row damaged, and a database that will not take the rest.
        val lines = sample.lines()
        val damaged = listOf(lines.first().replace("\"profileName\":\"Zoé & Max 🧗\",", "")) +
            lines.drop(1).map { it.replaceFirst("\"kindRaw\":\"climb", "\"kindRaw\":\"0climb") }
        open(damaged.joinToString("\n"))
        assertEquals(1, assertNotNull(importing()?.backup).skipped)
        shot("5-by-its-date")
        runBlocking { application.database.logs().all().forEach { application.database.logs().delete(it.id) } }
        application.database.openHelper.writableDatabase
            .execSQL("CREATE TRIGGER full BEFORE INSERT ON WorkoutLog BEGIN SELECT RAISE(ABORT, 'full'); END")
        tap(confirm)
        settle { importing()?.problem != null }
        shot("6-could-not-save")
        compose.runOnIdle { presentation().importing = null }
        open(sample.dropLast(20))
        shot("7-refused")
        compose.runOnIdle { presentation().importing = null }
        open(sample.replaceFirst("\"version\":1", "\"version\":2"))
        shot("8-newer")
        compose.runOnIdle { presentation().importing = null }
        // As long as a name can be, at both ends, and somebody else to tell it from.
        val longest = "Maximiliane Featherstonehaugh-Cholmondeley van der Westhuizen".take(60)
        compose.runOnIdle {
            application.storeScope.launch {
                application.profiles.rename(ProfileID.own, longest)
                application.profiles.add("Maximilian-Alexander")
            }
        }
        settle { application.profiles.name(ProfileID.own) == longest && application.profiles.people.size == 2 }
        open(sample.replaceFirst("Zoé & Max 🧗", longest))
        button(into.format(longest)).assertIsWhole()
        shot("11-longest-name")
        compose.runOnIdle { presentation().importing = null }

        ask("backup.export").answer(Uri.fromFile(File(application.cacheDir, "mine.jsonl")))
        settle { presentation().exporting?.step != BackupExport.Step.Writing }
        reach("backup.import")
        shot("9-exported")
        runBlocking {
            application.database.openHelper.writableDatabase.execSQL("DROP TRIGGER full")
            application.database.logs().upsert(WorkoutLogEntity(id = UUID.randomUUID(), startedAt = Instant.EPOCH,
                finishedAt = Instant.EPOCH))
        }
        ask("backup.export").answer(Uri.fromFile(File(application.cacheDir, "mine.jsonl")))
        settle { presentation().exporting?.step != BackupExport.Step.Writing }
        assertEquals(1, assertIs<BackupExport.Step.LeftOut>(presentation().exporting?.step).rows)
        shot("10-left-out")
        compose.runOnIdle { presentation().exporting = null }
        compose.runOnIdle { application.storeScope.launch { application.profiles.run { show(people.last()) } } }
        settle { !application.profiles.active.id.isOwn }
        button(settings).performClick()
        reach("backup.import")
        shot("12-card-of-somebody-else")
    }
}
