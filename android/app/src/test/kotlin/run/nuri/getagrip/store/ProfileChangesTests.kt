// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.store

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.RepSummary
import run.nuri.getagrip.engine.RoutineDraft
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.runner.FinishedSessionDraft
import run.nuri.getagrip.runner.FinishedSessionDraftStore
import run.nuri.getagrip.ui.history.ShareCache
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private val Context.damagedSettings by settingsFile("damaged")

/// Who there is, from one run of the app to the next: added, renamed, deleted, found and
/// lost. Over the real settings file and real databases; a relaunch is a second set of
/// stores over the same files.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProfileChangesTests {
    private val context = RuntimeEnvironment.getApplication()
    private val runs = mutableListOf<Run>()

    /// One run of the app.
    private inner class Run(
        file: DataStore<Preferences> = context.settingsDataStore,
        undoWindowMillis: Long = 60_000,
    ) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val settings = SettingsStore(context, scope, file)
        val profiles = Profiles(context, DayClock(), settings, NoAlarms, scope, undoWindowMillis)
        val seen = mutableSetOf(profiles.own)

        init { runs += this }

        suspend fun started() = apply { profiles.start() }

        suspend fun show(id: ProfileID): ProfileWorld {
            assertTrue(profiles.show(id))
            return profiles.active.also { seen += it }
        }

        suspend fun add(name: String): ProfileWorld = show(assertNotNull(profiles.add(name)))

        fun names() = profiles.people.map(profiles::name)

        /// Killed: nothing of it does anything more.
        fun kill() {
            seen += profiles.active
            runBlocking { scope.coroutineContext[Job]!!.children.toList().filter { it.isActive }.forEach { it.cancel() } }
            scope.cancel()
            seen.forEach { it.database.close() }
            runs -= this
        }
    }

    private object NoAlarms : AlarmScheduler {
        override suspend fun apply(planned: List<ReminderPlanner.PlannedReminder>) = Unit
    }

    /// The settings file, refusing or holding up the next writes.
    private class FileWithTrouble(private val real: DataStore<Preferences>) : DataStore<Preferences> by real {
        var onWrite: (suspend () -> Unit)? = null
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            onWrite?.invoke()
            return real.updateData(transform)
        }
    }

    @Before fun empty() = wipe()
    @After fun tearDown() {
        runs.toList().forEach { it.kill() }
        wipe()
    }

    private fun wipe() {
        runBlocking { context.settingsDataStore.edit { it.clear() } }
        context.databaseList().forEach { context.deleteDatabase(it) }
        context.getDatabasePath("x").parentFile?.listFiles()?.forEach { it.deleteRecursively() }
        context.filesDir.listFiles()?.filter { it.isFile }?.forEach { it.delete() }
    }

    private fun storedKeys(): Set<String> =
        runBlocking { context.settingsDataStore.data.first() }.asMap().keys.map { it.name }.toSet()

    private fun ProfileID.exists() = context.getDatabasePath(databaseName).exists()
    private fun drafts(id: ProfileID) = FinishedSessionDraftStore(File(context.filesDir, id.sessionDraftFileName))

    private fun routine(name: String) = RoutineDraft.blank(name).copy(
        plan = SessionPlan(name = name, sets = listOf(SetPlan(repsPerSide = 3))))

    private fun unsaved(name: String) = FinishedSessionDraft(
        id = UUID.randomUUID(), templateID = null, templateName = name, sessionsPerDayTarget = 2,
        plan = SessionPlan(name = name, sets = listOf(SetPlan(repsPerSide = 1))),
        reps = listOf(RepSummary(grip = GripSpec(), heldSeconds = 10.0)),
        startedAt = Instant.now().minusSeconds(600), finishedAt = Instant.now())

    /// Something of theirs in every place a person has.
    private suspend fun ProfileWorld.fill(name: String) {
        assertNotNull(templates.create(routine(name)))
        settings.setBodyWeightKg(60.0)
        settings.setDraftStash("{}")
        settings.setLastStartedRoutineID(UUID.randomUUID())
        settings.setLastStartedDayRaw(20_500)
        assertTrue(sessionDrafts.save(unsaved(name)))
    }

    private suspend fun Run.finishWrites() = scope.coroutineContext[Job]!!.children.toList().joinAll()

    // MARK: - Names

    @Test fun withNobodyAddedThereIsOnlyYouAndNothingIsWritten() = runBlocking<Unit> {
        val run = Run().started()
        assertEquals(listOf("Me"), run.names())
        assertNull(run.profiles.givenName(ProfileID.own))
        assertFalse(run.profiles.isOpening)
        assertEquals(emptySet(), storedKeys())
        assertFalse(run.profiles.delete(ProfileID.own), "yours is never deleted")
        assertNull(run.profiles.lastDeleted)
    }

    /// The copy is theirs alone: their own ids, no reminders, and yours untouched.
    @Test fun somebodyNewStartsFromTheRoutinesOfSomebodyWhoHasSome() = runBlocking<Unit> {
        val run = Run().started()
        assertEquals(emptyList(), run.profiles.routinesToCopy(), "nobody else is here")
        val morning = assertNotNull(run.profiles.own.templates.create(routine("Morning").copy(remindersEnabled = true)))
        val evening = assertNotNull(run.profiles.own.templates.create(routine("Evening").copy(remindersEnabled = false)))
        val zoe = run.add("Zoe")
        val alex = run.add("Alex")
        val source = run.profiles.routinesToCopy().single()
        assertEquals(ProfileID.own, source.id, "Zoe has none to give")
        assertEquals(listOf("Morning", "Evening"), source.routines.map { it.plan.name }, "in your order")

        val first = assertNotNull(alex.templates.addCopies(source.routines.takeLast(1)))
        assertEquals(listOf(first), alex.templates.routines.map { it.id }, "the one Today turns to")
        assertEquals(listOf("Evening"), alex.templates.routines.map { it.name }, "only what was chosen")
        assertNotNull(alex.templates.addCopies(source.routines))
        assertEquals(listOf("Evening", "Morning", "Evening 2"), alex.templates.routines.map { it.name }, "no two alike")
        assertNotNull(alex.templates.delete(alex.templates.routines.first()))
        val theirs = alex.templates.routines
        assertTrue(theirs.none { it.remindersEnabled })
        assertTrue(theirs.none { it.id == morning.id || it.id == evening.id })
        val yours = assertNotNull(run.profiles.own.gateway.allRoutines()).sortedBy { it.sortIndex }
        assertEquals(yours.map { it.draft.plan.sets.map(SetPlan::repsPerSide) }, theirs.map { it.draft.plan.sets.map(SetPlan::repsPerSide) })
        assertEquals(listOf(true, false), yours.map { it.remindersEnabled }, "yours keep theirs")

        run.show(zoe.id)
        assertEquals(listOf(ProfileID.own, alex.id), run.profiles.routinesToCopy().map { it.id }, "now there are two to choose from")
    }

    @Test fun namesLastAndSoDoesWhoWasOnScreen() = runBlocking<Unit> {
        var run = Run().started()
        val alex = run.add("  Alex\n ")
        assertEquals(listOf("Me", "Alex"), run.names())
        val sam = run.add("Sam")
        assertTrue(run.profiles.rename(ProfileID.own, "Nour"))
        assertTrue(run.profiles.rename(alex.id, "Al"))
        assertEquals(listOf("Nour", "Al", "Sam"), run.names())
        assertNotNull(sam.templates.create(routine("Evening")))
        run.kill()

        run = Run()
        assertSame(run.profiles.own, run.profiles.active)
        run.started()
        assertEquals(listOf("Nour", "Al", "Sam"), run.names())
        assertEquals(sam.id, run.profiles.active.id, "the last person used is back")
        assertEquals(listOf("Evening"), run.profiles.active.templates.routines.map { it.name }, "and already read")
        run.show(ProfileID.own)
        run.kill()

        run = Run().started()
        assertTrue(run.profiles.active.id.isOwn)
        assertEquals("Nour", run.profiles.givenName(ProfileID.own))
    }

    /// Two people may have one name; a name is never what tells them apart.
    @Test fun twoPeopleMayShareAName() = runBlocking<Unit> {
        val run = Run().started()
        val one = run.add("Alex")
        val two = run.add("Alex")
        assertNotEquals(one.id, two.id)
        assertEquals(listOf("Me", "Alex", "Alex"), run.names())
    }

    @Test fun aNameThatCannotBeKeptMakesNobody() = runBlocking<Unit> {
        val file = FileWithTrouble(context.settingsDataStore)
        val run = Run(file).started()
        file.onWrite = { throw IOException("full") }
        assertNull(run.profiles.add("Alex"))
        assertFalse(run.profiles.rename(ProfileID.own, "Nour"))
        assertEquals(listOf("Me"), run.names())
        assertTrue(run.profiles.active.id.isOwn)
        assertEquals(listOf("getagrip"), context.databaseList().filter { it.startsWith("getagrip-") } + "getagrip")
    }

    // MARK: - Deleting

    @Test fun deletingShowsYouAndUndoBringsThemBackWhole() = runBlocking<Unit> {
        val run = Run().started()
        val alex = run.add("Alex")
        alex.fill("Evening")
        assertTrue(run.profiles.delete(alex.id))
        assertTrue(run.profiles.active.id.isOwn)
        assertEquals(listOf("Me"), run.names())
        assertEquals(alex.id, run.profiles.lastDeleted)
        assertEquals("Alex", run.profiles.name(alex.id), "still named, for the bar that offers them back")
        assertTrue(alex.id.exists(), "an open database is never deleted")

        run.profiles.undoDelete()
        assertNull(run.profiles.lastDeleted)
        assertSame(alex, run.profiles.active)
        assertEquals(listOf("Evening"), run.profiles.active.templates.routines.map { it.name })
        assertNotNull(alex.sessionDrafts.load())
        run.finishWrites()
        run.kill()

        val next = Run().started()
        assertEquals(listOf("Me", "Alex"), next.names())
        assertEquals(alex.id, next.profiles.active.id)
        assertEquals(60.0, next.profiles.active.settings.bodyWeightKg)
    }

    @Test fun theOfferEndsByItselfAndThePersonStaysGone() = runBlocking<Unit> {
        val run = Run(undoWindowMillis = 50).started()
        val alex = run.add("Alex")
        assertTrue(run.profiles.delete(alex.id))
        while (run.profiles.lastDeleted != null) delay(10)
        run.profiles.undoDelete()
        assertEquals(listOf("Me"), run.names())
    }

    /// The write that would have marked them never finished.
    @Test fun killedBeforeTheMarkNothingIsDeleted() = runBlocking<Unit> {
        val file = FileWithTrouble(context.settingsDataStore)
        val run = Run(file).started()
        val alex = run.add("Alex")
        alex.fill("Evening")
        run.finishWrites()
        val writing = CompletableDeferred<Unit>()
        file.onWrite = { writing.complete(Unit); awaitCancellation() }
        val deleting = run.scope.launch { run.profiles.delete(alex.id) }
        writing.await()
        assertSame(alex, run.profiles.active, "nobody is switched before the mark is on disk")
        assertNull(run.profiles.lastDeleted)
        run.kill()
        assertTrue(deleting.isCompleted)

        val next = Run().started()
        assertEquals(listOf("Me", "Alex"), next.names())
        assertEquals(alex.id, next.profiles.active.id)
        assertEquals(listOf("Evening"), next.profiles.active.templates.routines.map { it.name })
        assertNotNull(next.profiles.active.sessionDrafts.load())
        assertEquals(60.0, next.profiles.active.settings.bodyWeightKg)
    }

    @Test fun killedAfterTheMarkTheNextLaunchDeletesThemAndNobodyElse() = runBlocking<Unit> {
        val run = Run().started()
        run.profiles.own.fill("Morning")
        val sam = run.add("Sam")
        sam.fill("Noon")
        val alex = run.add("Alex")
        alex.fill("Evening")
        run.finishWrites()
        val before = storedKeys()
        val shared = File(ShareCache.directory(context), "last/alex.csv").apply { parentFile!!.mkdirs() }
        shared.writeText("everything Alex pulled")
        assertTrue(run.profiles.delete(alex.id))
        run.kill()
        assertTrue(alex.id.exists())

        val next = Run().started()
        assertNull(next.profiles.lastDeleted, "the offer went with the app")
        assertEquals(listOf("Me", "Sam"), next.names())
        assertTrue(next.profiles.active.id.isOwn)
        assertFalse(alex.id.exists())
        assertEquals(emptyList(), context.databaseList().filter { alex.id.extra.toString() in it }, "nor its side files")
        assertNull(drafts(alex.id).load())
        assertFalse(shared.exists(), "nor what was last shared of them")
        assertEquals(before.filterNot { it.endsWith("." + alex.id.extra) }.toSet(), storedKeys())
        assertNull(next.settings.profileList.extra(alex.id.extra!!))

        next.profiles.own.templates.syncDerived()
        listOf(ProfileID.own to "Morning", sam.id to "Noon").forEach { (id, name) ->
            val world = next.show(id)
            assertEquals(listOf(name), world.templates.routines.map { it.name })
            assertEquals(name, assertNotNull(world.sessionDrafts.load()).templateName)
            assertEquals(60.0, world.settings.bodyWeightKg)
        }
    }

    /// Killed inside the clean-up, or the file could not go: the mark is still there.
    @Test fun aCleanUpCutShortIsFinishedByTheNextLaunch() = runBlocking<Unit> {
        val run = Run().started()
        val alex = run.add("Alex")
        alex.fill("Evening")
        val sam = run.add("Sam")
        sam.fill("Noon")
        run.finishWrites()
        assertTrue(run.profiles.delete(alex.id))
        assertTrue(run.profiles.delete(sam.id))
        run.kill()
        // Alex's file is already gone; Sam's will not go.
        context.deleteDatabase(alex.id.databaseName)
        context.deleteDatabase(sam.id.databaseName)
        val stuck = File(context.getDatabasePath(sam.id.databaseName), "stuck")
        assertTrue(stuck.mkdirs())

        val second = Run().started()
        assertEquals(listOf("Me"), second.names(), "neither is shown again")
        assertEquals(listOf(sam.id.extra), second.settings.profileList.extras.map { it.id })
        assertTrue(storedKeys().none { it.endsWith("." + alex.id.extra) })
        second.kill()

        stuck.parentFile!!.deleteRecursively()
        val third = Run().started()
        assertEquals(ProfileList(), third.settings.profileList)
        assertTrue(storedKeys().none { it.endsWith("." + sam.id.extra) })
    }

    @Test fun aMarkThatCannotBeWrittenChangesNothingAndSaysSo() = runBlocking<Unit> {
        val file = FileWithTrouble(context.settingsDataStore)
        val run = Run(file).started()
        val alex = run.add("Alex")
        file.onWrite = { throw IOException("full") }
        assertFalse(run.profiles.delete(alex.id))
        assertEquals(Profiles.Problem.couldNotSave, run.profiles.problem)
        assertSame(alex, run.profiles.active)
        assertNull(run.profiles.lastDeleted)

        file.onWrite = null
        run.profiles.problem = null
        assertTrue(run.profiles.delete(alex.id))
        file.onWrite = { throw IOException("full") }
        run.profiles.undoDelete()
        assertEquals(Profiles.Problem.couldNotSave, run.profiles.problem)
        assertEquals(alex.id, run.profiles.lastDeleted, "offered again")
        file.onWrite = null
        run.profiles.undoDelete()
        assertSame(alex, run.profiles.active)
    }

    /// Their workout is still going: it stays theirs, and you are shown when it ends.
    @Test fun deletingSomebodyWithSomethingUpWaitsForIt() = runBlocking<Unit> {
        val run = Run().started()
        val alex = run.add("Alex")
        assertTrue(run.profiles.delete(alex.id) { false })
        assertSame(alex, run.profiles.active)
        assertTrue(run.profiles.asksForYou)
        run.show(ProfileID.own)
        assertFalse(run.profiles.asksForYou)
    }

    // MARK: - A database the settings file does not know

    @Test fun aDatabaseMissingFromTheListIsShownAndNeverDeleted() = runBlocking<Unit> {
        val run = Run().started()
        val alex = run.add("Alex")
        alex.fill("Evening")
        run.finishWrites()
        run.kill()
        // The settings file came back empty: a restore that failed, or a damaged file.
        context.settingsDataStore.edit { it.clear() }

        var next = Run().started()
        assertTrue(next.profiles.active.id.isOwn)
        assertEquals(listOf("Me", "Profile"), next.names())
        val found = next.show(next.profiles.people.last())
        assertEquals(alex.id, found.id)
        assertEquals(listOf("Evening"), found.templates.routines.map { it.name })
        next.kill()

        next = Run().started()
        assertEquals(alex.id, next.profiles.active.id, "reopened without ever having been named")
        assertTrue(next.profiles.rename(alex.id, "Alex"))
        assertEquals(listOf("Me", "Alex"), next.names())
        assertTrue(next.profiles.delete(alex.id))
        next.kill()
        assertEquals(listOf("Me"), Run().started().names())
        assertFalse(alex.id.exists())
    }

    /// The file itself unreadable, where every start used to end in a crash.
    @Test fun aDamagedSettingsFileCostsTheNamesAndNobody() = runBlocking<Unit> {
        val run = Run().started()
        val alex = run.add("Alex").apply { fill("Evening") }.id
        run.finishWrites()
        run.kill()
        context.preferencesDataStoreFile("damaged").apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(512))

        val next = Run(context.damagedSettings).started()
        assertEquals(listOf("Me", "Profile"), next.names())
        assertTrue(alex.exists())
        assertEquals(listOf("Evening"), next.show(alex).templates.routines.map { it.name })
        assertTrue(next.profiles.rename(alex, "Alex"), "and it can be written again")
        assertEquals(listOf("Me", "Alex"), next.names())
    }

    // MARK: - Somebody who cannot be opened

    private fun assertLeftAlone(run: Run, id: ProfileID) {
        assertTrue(run.profiles.active.id.isOwn, "you are on screen")
        assertFalse(run.profiles.isOpening)
        assertEquals(Profiles.Problem.couldNotOpen, run.profiles.problem)
        assertEquals(id.extra, run.settings.profileList.active, "and they are still the one to open on")
        assertEquals("Evening", assertNotNull(drafts(id).load()).templateName, "their unsaved session waits")
        assertEquals(listOf("Me", "Alex"), run.names())
    }

    private suspend fun somebodyOnScreen(): ProfileID {
        val run = Run().started()
        val alex = run.add("Alex")
        alex.fill("Evening")
        run.finishWrites()
        run.kill()
        return alex.id
    }

    /// SQLite's own answer to a file it cannot read is to delete it and start an empty one.
    @Test fun aDamagedDatabaseIsKeptAndYouAreShown() = runBlocking<Unit> {
        val alex = somebodyOnScreen()
        val file = context.getDatabasePath(alex.databaseName)
        val whole = file.readBytes()
        val damaged = ByteArray(whole.size) { 7 }
        file.writeBytes(damaged)

        val run = Run().started()
        assertLeftAlone(run, alex)
        assertTrue(damaged.contentEquals(file.readBytes()), "the file is as it was, not a new one")
        run.kill()

        file.writeBytes(whole)
        val next = Run().started()
        assertEquals(alex, next.profiles.active.id, "back as soon as it can be read")
        assertEquals(listOf("Evening"), next.profiles.active.templates.routines.map { it.name })
        assertNull(next.profiles.problem)
    }

    /// What made it fail is over: another try in the same run works.
    @Test fun somebodyWhoCouldNotBeOpenedCanBeTriedAgain() = runBlocking<Unit> {
        val alex = somebodyOnScreen()
        val file = context.getDatabasePath(alex.databaseName)
        val aside = File(context.filesDir, "aside")
        assertTrue(file.renameTo(aside))
        assertTrue(File(file, "in the way").mkdirs())
        val run = Run().started()
        assertLeftAlone(run, alex)
        assertFalse(run.profiles.show(alex))

        file.deleteRecursively()
        assertTrue(aside.renameTo(file))
        run.profiles.problem = null
        assertEquals(listOf("Evening"), run.show(alex).templates.routines.map { it.name })
        assertNull(run.profiles.problem)
    }

    /// Chosen, and gone from disk and list alike: there is nobody to fail to open.
    @Test fun anActiveIdThatIsNobodyOpensYouQuietly() = runBlocking<Unit> {
        val run = Run()
        assertTrue(run.settings.setProfileList(ProfileList(active = UUID.randomUUID())))
        run.kill()
        val next = Run().started()
        assertTrue(next.profiles.active.id.isOwn)
        assertNull(next.profiles.problem)
        assertEquals(listOf("getagrip"), (context.databaseList().filter { it.startsWith("getagrip-") } + "getagrip"))
    }

    // MARK: - A reminder

    @Test fun aLaunchFromAReminderOpensOnYou() = runBlocking<Unit> {
        val alex = somebodyOnScreen()
        val run = Run()
        run.profiles.askForYou()
        run.started()
        assertTrue(run.profiles.active.id.isOwn)
        assertFalse(run.profiles.isOpening)
        assertEquals(listOf("Me", "Alex"), run.names())
        run.show(ProfileID.own)
        assertFalse(run.profiles.asksForYou)
        assertNull(run.settings.profileList.active)
        assertNotNull(drafts(alex).load())
    }

    @Test fun somethingThatCameUpMeanwhileStopsTheSwitch() = runBlocking<Unit> {
        val run = Run().started()
        val alex = run.add("Alex")
        run.profiles.askForYou()
        assertFalse(run.profiles.show(ProfileID.own) { false })
        assertSame(alex, run.profiles.active)
        assertTrue(run.profiles.asksForYou, "and you are still wanted")
        assertEquals(alex.id.extra, run.settings.profileList.active)
        assertNull(run.profiles.problem)
    }

    // MARK: - Any order of events

    /// What ought to be true, kept beside the app while it is put through anything at all:
    /// people come and go, writes fail, something is up when a change is asked for, and the
    /// app is killed anywhere in between.
    private inner class Expected(private val file: FileWithTrouble, private val random: Random) {
        private inner class Person(val id: ProfileID, var name: String?) {
            var deleted = false
            val routines = mutableListOf<String>()
        }

        private val you = Person(ProfileID.own, null)
        private val people = mutableListOf(you)
        private var shown = you
        private var opensOn = you
        private var offered: Person? = null
        private var wanted = false
        private var made = 0
        private var run = Run(file)
        val log = mutableListOf<String>()

        private fun here() = people.filterNot { it.deleted }

        private suspend fun check() {
            val profiles = run.profiles
            assertEquals(here().map { it.id }, profiles.people)
            assertEquals(here().map { it.name ?: "Me" }, run.names())
            assertEquals(shown.id, profiles.active.id)
            assertEquals(opensOn.id.extra, run.settings.profileList.active)
            assertEquals(offered?.id, profiles.lastDeleted)
            assertEquals(wanted, profiles.asksForYou)
            assertEquals(shown.routines.toSet(), profiles.active.templates.routines.map { it.name }.toSet())
            people.forEach { if (it.routines.isNotEmpty()) assertTrue(it.id.exists(), "${it.name} is on disk") }
        }

        suspend fun start() {
            run.started()
            check()
        }

        suspend fun step() {
            val profiles = run.profiles
            val fails = random.nextInt(5) == 0
            val free = random.nextInt(4) != 0
            file.onWrite = if (fails) ({ throw IOException("full") }) else null
            val what = random.nextInt(9)
            log += "$what fails=$fails free=$free"
            when (what) {
                0 -> {
                    val name = "Person ${made++}"
                    val id = profiles.add(name)
                    assertEquals(fails, id == null)
                    if (id != null) Person(id, name).let { people += it; opensOn = it }
                }
                1 -> {
                    val name = "Renamed ${made++}"
                    assertEquals(!fails, profiles.rename(shown.id, name))
                    if (!fails) shown.name = name
                }
                2, 3 -> {
                    val next = here().random(random)
                    val changed = profiles.show(next.id) { free }
                    assertEquals(free || next === shown, changed)
                    if (changed) arrived(next, fails)
                }
                4 -> {
                    val gone = shown
                    assertEquals(!fails && gone !== you, profiles.delete(gone.id) { free })
                    if (!fails && gone !== you) {
                        gone.deleted = true
                        if (opensOn === gone) opensOn = you
                        offered = gone
                        if (free) arrived(you, fails) else wanted = true
                    }
                }
                5 -> {
                    profiles.undoDelete { free }
                    val back = offered
                    if (back != null && !fails) {
                        back.deleted = false
                        offered = null
                        opensOn = back
                        if (shown === back) wanted = false else if (free) arrived(back, fails)
                    }
                }
                6 -> { profiles.askForYou(); wanted = true }
                7 -> {
                    val name = "Routine ${made++}"
                    assertNotNull(profiles.active.templates.create(routine(name)))
                    shown.routines += name
                }
                8 -> relaunch()
            }
            file.onWrite = null
            profiles.problem = null
            check()
        }

        private fun arrived(who: Person, fails: Boolean) {
            shown = who
            if (who === you) wanted = false
            if (!fails) opensOn = who
        }

        /// The mark is all that says who goes, and only the next run acts on it.
        private suspend fun relaunch() {
            file.onWrite = null
            run.kill()
            val gone = people.filter { it.deleted }
            people -= gone.toSet()
            offered = null
            wanted = random.nextInt(4) == 0
            shown = if (wanted) you else opensOn
            run = Run(file)
            run.settings.let { assertEquals(opensOn.id.extra, it.profileList.active) }
            if (wanted) run.profiles.askForYou()
            run.started()
            run.profiles.own.templates.syncDerived()
            gone.forEach { assertFalse(it.id.exists(), "${it.name} is gone") }
        }

        /// Everybody left has every routine they ever made, and nobody else's.
        suspend fun finish() {
            relaunch()
            here().forEach { person ->
                val world = run.show(person.id)
                assertEquals(person.routines.toSet(), world.templates.routines.map { it.name }.toSet(), "${person.name}")
            }
        }
    }

    @Test fun anyOrderOfChangesKeepsEverybodyAsTheyWere() {
        repeat(12) { seed ->
            wipe()
            runBlocking {
                val expected = Expected(FileWithTrouble(context.settingsDataStore), Random(seed))
                try {
                    expected.start()
                    repeat(40) { expected.step() }
                    expected.finish()
                } catch (failure: Throwable) {
                    throw AssertionError("seed $seed after ${expected.log.joinToString()}", failure)
                }
            }
            runs.toList().forEach { it.kill() }
        }
    }
}
