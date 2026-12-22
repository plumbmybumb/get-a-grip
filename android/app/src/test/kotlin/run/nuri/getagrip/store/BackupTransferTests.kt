// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.store

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteFullException
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import run.nuri.getagrip.data.forBackup
import run.nuri.getagrip.data.toEntity
import run.nuri.getagrip.engine.BackupCounts
import run.nuri.getagrip.engine.BackupCriticalForce
import run.nuri.getagrip.engine.BackupFormat
import run.nuri.getagrip.engine.BackupHeader
import run.nuri.getagrip.engine.BackupMax
import run.nuri.getagrip.engine.BackupReader
import run.nuri.getagrip.engine.BackupRoutine
import run.nuri.getagrip.engine.BackupRow
import run.nuri.getagrip.engine.BackupWorkout
import run.nuri.getagrip.engine.BackupWriter
import run.nuri.getagrip.engine.BlobCodec
import run.nuri.getagrip.engine.DayStamp
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.MaxSource
import run.nuri.getagrip.engine.PlanMath
import run.nuri.getagrip.engine.ReminderTime
import run.nuri.getagrip.engine.RepOutcome
import run.nuri.getagrip.engine.RepSummary
import run.nuri.getagrip.engine.RoutineDraft
import run.nuri.getagrip.engine.SessionKind
import run.nuri.getagrip.engine.Side
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/// A person's data out to a file and into somebody's database, over real database files.
/// `BackupTransferTests.swift` asks the same of the iPhone.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackupTransferTests {
    private val context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val clock = DayClock()
    private val alarms = CountingScheduler()
    /// One file for the whole test JVM, whatever the last test left in it.
    private val settings = runBlocking { context.settingsDataStore.edit { it.clear() } }.let { SettingsStore(context, scope) }
    private val profiles = Profiles(context, clock, settings, alarms, scope)
    private val opened = mutableSetOf<ProfileWorld>()
    private val folder = File(context.filesDir, "picked").apply { mkdirs() }
    private val copies = File(context.cacheDir, "backup-import")
    private val drafts = File(context.cacheDir, "backup-export")

    /// The rows both platforms test with, and what they write them as.
    private val fixture = File("../../Fixtures/backup/sample.jsonl").readBytes()
    private val sampleHeader = BackupReader(fixture.inputStream(), Instant.now()).header
    private val sample: List<BackupRow> = BackupReader(fixture.inputStream(), Instant.now())
        .let { reader -> generateSequence { reader.next() }.toList() }
    private val routine = sample.filterIsInstance<BackupRoutine>().first { it.name.isNotEmpty() }
    private val bareRoutine = sample.filterIsInstance<BackupRoutine>().first { it.name.isEmpty() }
    private val workout = sample.filterIsInstance<BackupWorkout>().first { it.resultsData.length > 2 }

    private class CountingScheduler : AlarmScheduler {
        var plans = 0
        var applied: List<ReminderPlanner.PlannedReminder> = emptyList()
        override suspend fun apply(planned: List<ReminderPlanner.PlannedReminder>) {
            plans += 1
            applied = planned
        }
    }

    @After fun tearDown() {
        opened += profiles.own
        opened.forEach { it.database.close() }
        scope.cancel()
        context.databaseList().forEach { context.deleteDatabase(it) }
        context.filesDir.listFiles()?.forEach { it.deleteRecursively() }
        copies.deleteRecursively()
        drafts.deleteRecursively()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
    }

    // MARK: - People and files

    private suspend fun somebody(id: UUID = UUID.randomUUID()): ProfileWorld {
        assertTrue(profiles.show(ProfileID(id)))
        return profiles.active.also { opened += it }
    }

    private suspend fun fill(world: ProfileWorld, rows: List<BackupRow>) = rows.forEach { row ->
        when (row) {
            is BackupRoutine -> world.database.routines()
                .upsert(row.toEntity(row.sortIndex, row.remindersEnabled).copy(name = row.name))
            is BackupWorkout -> world.database.logs().upsert(row.toEntity())
            is BackupMax -> world.database.maxes().upsert(row.toEntity())
            is BackupCriticalForce -> world.database.criticalForce().upsert(row.toEntity())
        }
    }

    private fun file(rows: List<BackupRow>, header: BackupHeader = BackupHeader(Instant.now())): File {
        val writer = BackupWriter(header)
        return File(folder, "${UUID.randomUUID()}.jsonl").apply {
            outputStream().buffered().use { out ->
                out.write(writer.firstLine)
                rows.forEach { out.write(assertNotNull(writer.line(it))) }
                out.write(writer.lastLine)
            }
        }
    }

    private suspend fun exported(world: ProfileWorld, header: BackupHeader = BackupHeader(Instant.now())): ByteArray =
        ByteArrayOutputStream().also { assertEquals(0, BackupTransfer.export(world.gateway, header) { it }) }.toByteArray()

    /// What is stored, as the lines a backup of it holds after its first.
    private suspend fun contents(world: ProfileWorld): String = exported(world).decodeToString().substringAfter("\n")

    private suspend fun until(condition: () -> Boolean) = withTimeout(60.seconds) { while (!condition()) delay(2) }

    private suspend fun read(file: Uri, into: ProfileWorld): BackupImport =
        BackupImport(context, file, into, "Me", scope).also { until { it.step != BackupImport.Step.Reading } }

    private suspend fun bring(file: File, into: ProfileWorld): BackupTransfer.Outcome {
        val backup = read(Uri.fromFile(file), into)
        backup.confirm()
        until { backup.step != BackupImport.Step.Writing }
        assertEquals(emptyList(), copies.list().orEmpty().toList(), "our copy is gone")
        return assertIs<BackupImport.Step.Done>(backup.step).outcome
    }

    // MARK: - Out

    @Test fun anExportIsTheFileBothAppsWrite() = runBlocking<Unit> {
        fill(profiles.own, sample.reversed())
        assertEquals(fixture.decodeToString(), exported(profiles.own, sampleHeader).decodeToString())
    }

    @Test fun anExportLandsWhereItWasAskedToAndSaysWhatStayedOut() = runBlocking<Unit> {
        settings.setBodyWeightKg(70.0)
        fill(profiles.own, sample)
        val file = File(folder, "mine.jsonl").apply { writeText("x".repeat(100_000)) }
        val whole = profiles.exportBackup(Uri.fromFile(file))
        until { whole.step != BackupExport.Step.Writing }
        assertEquals(BackupExport.Step.Saved, whole.step)
        val header = BackupReader(file.inputStream(), Instant.now()).header
        assertNull(header.profileName, "never renamed")
        assertEquals(70.0, header.bodyMassKg)

        profiles.rename(ProfileID.own, "Zoé")
        fill(profiles.own, listOf(workout.copy(id = UUID.randomUUID(), startedAt = Instant.EPOCH)))
        val short = profiles.exportBackup(Uri.fromFile(file))
        until { short.step != BackupExport.Step.Writing }
        assertEquals(BackupExport.Step.LeftOut(1), short.step)
        val read = BackupTransfer.check(context, Uri.fromFile(file), BackupTransfer.newCopy(context))
        assertEquals("Zoé", read.header.profileName)
        assertEquals(sample.size, read.counts.total, "whole, and longer than nothing left of the file before")

        until { whole.step == BackupExport.Step.Over }
        assertIs<BackupExport.Step.LeftOut>(short.step, "until it was read")
        short.acknowledge()
        assertEquals(BackupExport.Step.Over, short.step)
    }

    @Test fun aDatabaseThatCannotBeReadLeavesTheFileAlone() = runBlocking<Unit> {
        val theirs = somebody()
        theirs.database.close()
        val file = File(folder, "last week.jsonl").apply { writeText("last week's") }
        val export = profiles.exportBackup(Uri.fromFile(file))
        until { export.step != BackupExport.Step.Writing }
        assertEquals(BackupExport.Step.Failed, export.step)
        assertEquals("last week's", file.readText())
    }

    /// Opens for reading only, so nothing can be written to what it gives out.
    class FullDisk : ContentProvider() {
        val asked = mutableListOf<String>()
        /// What the document held before. Zero for one that was just made.
        var bytes = 0L
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            asked += mode
            val file = File.createTempFile("full", null, context!!.cacheDir)
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? = null.also { asked += method }
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun query(uri: Uri, a: Array<String>?, b: String?, c: Array<String>?, d: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.SIZE)).apply { addRow(arrayOf(bytes)) }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, a: String?, b: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, a: String?, b: Array<String>?) = 0
    }

    @Test fun halfABackupIsNotLeftBehind() = runBlocking<Unit> {
        fill(profiles.own, sample)
        val disk = Robolectric.setupContentProvider(FullDisk::class.java, "full.disk")
        val export = profiles.exportBackup(Uri.parse("content://full.disk/document/1"))
        until { export.step != BackupExport.Step.Writing }
        assertEquals(BackupExport.Step.Failed, export.step)
        assertEquals(listOf("wt", "android:deleteDocument"), disk.asked)
        assertEquals(emptyList(), drafts.list().orEmpty().toList(), "nor in our own folder")
    }

    /// Theirs from last week: not deleted, and not even opened before there is a whole one to
    /// put in its place.
    @Test fun aFailedExportOverAnOlderBackupDoesNotDeleteIt() = runBlocking<Unit> {
        fill(profiles.own, sample)
        val disk = Robolectric.setupContentProvider(FullDisk::class.java, "full.disk").apply { bytes = 4_096 }
        suspend fun export() {
            val export = profiles.exportBackup(Uri.parse("content://full.disk/document/1"))
            until { export.step != BackupExport.Step.Writing }
            assertEquals(BackupExport.Step.Failed, export.step)
        }
        // No room for ours.
        drafts.writeText("in the way")
        export()
        assertEquals(emptyList(), disk.asked)
        drafts.delete()
        export()
        assertEquals(listOf("wt"), disk.asked)
    }

    // MARK: - In

    @Test fun aBackupMovesEverythingAndASecondTimeNothing() = runBlocking<Unit> {
        val (from, to) = profiles.own to somebody()
        val rows = sample.map { if (it is BackupRoutine) it.copy(name = it.name.ifEmpty { "Daily no-hangs" }) else it }
        fill(from, rows)
        val file = file(sample, BackupHeader(Instant.now(), "Zoé", 68.45))

        val first = bring(file, to)
        assertEquals(BackupTransfer.Outcome(BackupCounts(routines = 2, workouts = 2, maxes = 2, criticalForces = 1), 0), first)
        // Both sides, with the one difference there is meant to be.
        from.database.routines().all().forEach { from.database.routines().upsert(it.copy(remindersEnabled = false)) }
        val after = contents(to)
        assertEquals(contents(from), after)
        assertEquals(68.45, to.settings.bodyWeightKg)
        assertEquals(2, to.templates.routines.size, "what the screens read")
        until { to.historyFeed.logs.size == 2 }

        to.settings.setBodyWeightKg(70.0)
        assertEquals(BackupTransfer.Outcome(BackupCounts(), 7), bring(file, to))
        assertEquals(after, contents(to))
        assertEquals(70.0, to.settings.bodyWeightKg, "theirs stays")
    }

    @Test fun aFileFromThisDeviceChangesNothing() = runBlocking<Unit> {
        val own = profiles.own
        val store = own.templates
        assertNotNull(store.create(RoutineDraft.starter.copy(remindersEnabled = true, reminders = listOf(ReminderTime(7, 30)))))
        assertNotNull(store.create(RoutineDraft.maxDay))
        assertNotNull(store.recordLoggedSession(SessionKind.climbLimit, minutes = 90))
        assertTrue(store.recordMax(31.5, GripSpec(), MaxSource.measured, Side.left))
        settings.setBodyWeightKg(70.0)
        val before = assertNotNull(own.gateway.everything())
        val planned = alarms.applied
        assertTrue(planned.isNotEmpty())

        val export = File(folder, "mine.jsonl").apply { writeBytes(exported(own, BackupHeader(Instant.now(), bodyMassKg = 65.0))) }
        val outcome = bring(export, own)
        assertEquals(BackupCounts(), outcome.added)
        assertEquals(before.routines.size + before.logs.size + before.maxes.size, outcome.alreadyHere)
        val after = assertNotNull(own.gateway.everything())
        assertEquals(before.routines, after.routines)
        assertEquals(before.logs, after.logs)
        assertEquals(before.maxes, after.maxes)
        assertEquals(planned, alarms.applied)
        assertEquals(70.0, settings.bodyWeightKg)
    }

    /// The same ids with something else in them: what is here stays as it is.
    @Test fun aWorkoutAMaxAndATestAreNeverWrittenOver() = runBlocking<Unit> {
        fun changed(rows: List<BackupRow>) = rows.mapNotNull { row ->
            when (row) {
                is BackupWorkout -> row.copy(notes = "Changed here", rpe = 9)
                is BackupMax -> row.copy(kg = 99.5)
                is BackupCriticalForce -> row.copy(note = "Changed here", criticalForceKg = 9.0)
                is BackupRoutine -> null
            }
        }
        fill(profiles.own, changed(sample))
        val before = contents(profiles.own)
        val outcome = bring(file(sample.filterNot { it is BackupRoutine }), profiles.own)
        assertEquals(BackupTransfer.Outcome(BackupCounts(), 5), outcome)
        assertEquals(before, contents(profiles.own))
    }

    @Test fun aNewerRoutineWinsAndKeepsItsPlaceAndItsReminderSwitch() = runBlocking<Unit> {
        val first = bareRoutine.copy(name = "First", sortIndex = 0)
        val ours = routine.copy(sortIndex = 1, remindersEnabled = true)
        fill(profiles.own, listOf(first, ours))
        profiles.own.templates.syncDerived()

        val newer = ours.copy(
            name = "Renamed elsewhere", holdSeconds = 33, remindersData = "[600]", remindersEnabled = false,
            isOnDemand = false, sortIndex = 0, updatedAt = ours.updatedAt.plusMillis(1),
        )
        val older = first.copy(name = "Never", updatedAt = first.updatedAt.minusMillis(1))
        val looked = read(Uri.fromFile(file(listOf(newer, older, routine.copy(id = UUID(7, 1))))), profiles.own)
        assertEquals(1, looked.backup?.updates, "said before the confirm")
        looked.close()
        assertEquals(BackupTransfer.Outcome(BackupCounts(routines = 1), 1), bring(file(listOf(newer, older)), profiles.own))

        val shown = profiles.own.templates.routines
        assertEquals(listOf("First", "Renamed elsewhere"), shown.map { it.name })
        assertEquals(newer.toEntity(sortIndex = 1, remindersEnabled = true), shown.last())
        assertEquals(listOf(10 to 0), alarms.applied.map { it.hour to it.minute }.distinct(),
            "yours are planned from what came in")

        val same = newer.copy(name = "Same moment")
        assertEquals(BackupTransfer.Outcome(BackupCounts(), 1), bring(file(listOf(same)), profiles.own))
        assertEquals("Renamed elsewhere", profiles.own.templates.routines.last().name)
    }

    @Test fun newRoutinesComeLastInTheirOwnOrderWithRemindersOff() = runBlocking<Unit> {
        assertNotNull(profiles.own.templates.create(RoutineDraft.starter))
        val rows = List(4) {
            routine.copy(id = UUID(7, it.toLong()), name = "R$it", sortIndex = 3 - it, remindersEnabled = true)
        }
        bring(file(rows), profiles.own)
        val routines = profiles.own.database.routines().all().sortedBy { it.sortIndex }
        assertEquals(listOf("R3", "R2", "R1", "R0"), routines.drop(1).map { it.name })
        assertEquals(listOf(0, 1, 2, 3, 4), routines.map { it.sortIndex })
        assertTrue(routines.drop(1).none { it.remindersEnabled })
        assertTrue(routines.drop(1).all { it.remindersData == routine.remindersData }, "the times are kept for later")
    }

    /// What there is to say about reminders: only routines that were not here before, and only
    /// those that had them.
    @Test fun onlyNewRoutinesCountAsHavingLostTheirReminders() = runBlocking<Unit> {
        val here = routine.copy(remindersEnabled = true)
        fill(profiles.own, listOf(here))
        val updated = here.copy(name = "Updated", updatedAt = here.updatedAt.plusMillis(1))
        assertEquals(0, bring(file(listOf(updated)), profiles.own).newWithReminders)

        fun new(id: Long, reminds: Boolean) = routine.copy(id = UUID(7, id), remindersEnabled = reminds)
        val more = listOf(updated.copy(updatedAt = updated.updatedAt.plusMillis(1)), new(1, true), new(2, false), new(3, true))
        val outcome = bring(file(more), profiles.own)
        assertEquals(4, outcome.added.routines)
        assertEquals(2, outcome.newWithReminders)
        assertEquals(0, bring(file(more), profiles.own).newWithReminders, "a second time there is nothing new")
    }

    @Test fun anImportIntoSomebodyElseReachesNobodyElse() = runBlocking<Unit> {
        val own = profiles.own
        assertNotNull(own.templates.create(RoutineDraft.starter))
        val before = contents(own)
        val theirs = somebody()
        fill(theirs, listOf(routine.copy(remindersEnabled = false)))
        theirs.templates.syncDerived()
        val plans = alarms.plans
        val newer = routine.copy(updatedAt = routine.updatedAt.plusMillis(1), remindersEnabled = true)
        bring(file(sample.map { if (it is BackupRoutine && it.id == newer.id) newer else it }), theirs)
        assertEquals(before, contents(own))
        assertNull(settings.bodyWeightKg)
        assertEquals(2, theirs.database.logs().all().size)
        assertTrue(theirs.database.routines().all().none { it.remindersEnabled })
        assertEquals(plans, alarms.plans, "only yours are ever planned")
    }

    @Test fun anUndoStillOnOfferEndsWithAnImport() = runBlocking<Unit> {
        val own = profiles.own
        val store = own.templates
        fill(own, sample)
        store.syncDerived()
        assertTrue(store.deleteSession(workout.toEntity()))
        assertTrue(store.delete(assertNotNull(store.routine(routine.id))))
        assertNotNull(store.lastDeleted)
        bring(file(sample), own)
        assertNull(store.lastDeleted)
        assertNull(store.lastDeletedSession)
        val before = contents(own)
        store.undoDelete()
        store.undoDeleteSession()
        assertEquals(before, contents(own))
        assertEquals(sample.size, assertNotNull(own.gateway.everything()).forBackup().size)
    }

    // MARK: - Nothing changed

    @Test fun whatCannotBeReadIsRefusedAndNothingIsStored() = runBlocking<Unit> {
        val whole = file(sample).readBytes()
        fun picked(name: String, bytes: ByteArray) = Uri.fromFile(File(folder, name).apply { writeBytes(bytes) })
        val huge = File(folder, "huge.jsonl")
        RandomAccessFile(huge, "rw").use { it.setLength(BackupFormat.maxFileBytes + 1L) }
        val unreadable = listOf(
            picked("cut.jsonl", whole.copyOf(whole.size - 40)), picked("empty.jsonl", ByteArray(0)),
            picked("picture.png", ByteArray(9_000) { (it * 31).toByte() }),
            Uri.fromFile(huge), Uri.fromFile(File(folder, "gone.jsonl")), Uri.fromFile(folder), Uri.parse("content://nobody/1"),
        )
        for (file in unreadable) {
            assertEquals(BackupProblem.couldNotRead, assertIs<BackupImport.Step.Refused>(read(file, profiles.own).step).problem, "$file")
        }
        val newer = picked("newer.jsonl", whole.decodeToString().replaceFirst("\"version\":1", "\"version\":2").encodeToByteArray())
        val refused = read(newer, profiles.own)
        assertEquals(BackupProblem.needsNewerApp, assertIs<BackupImport.Step.Refused>(refused.step).problem)
        refused.confirm()
        assertIs<BackupImport.Step.Refused>(refused.step)
        assertEquals(emptyList(), assertNotNull(profiles.own.gateway.everything()).forBackup())
        assertEquals(emptyList(), copies.list().orEmpty().toList())
    }

    @Test fun rowsThatCannotBeReadAreCountedAndTheRestIsStored() = runBlocking<Unit> {
        val lines = file(sample).readLines().toMutableList()
        val at = lines.indexOfFirst { workout.id.toString().uppercase() in it }
        lines[at] = lines[at].replaceFirst("\"dayKey\":", "\"dayKey\":-")
        val file = File(folder, "damaged.jsonl").apply { writeText(lines.joinToString("\n", postfix = "\n")) }
        val backup = read(Uri.fromFile(file), profiles.own)
        assertEquals(1, assertNotNull(backup.backup).skipped)
        assertEquals(1, assertNotNull(backup.backup).counts.workouts)
        backup.confirm()
        until { backup.step is BackupImport.Step.Done }
        assertEquals(sample.size - 1, assertNotNull(profiles.own.gateway.everything()).forBackup().size)
    }

    /// Our own copy, gone wrong between the two readings: rows went in, and none stay.
    @Test fun aFailureHalfwayStoresNothing() = runBlocking<Unit> {
        val own = profiles.own
        fill(own, listOf(routine))
        val before = contents(own)
        val newer = sample.map { if (it is BackupRoutine) it.copy(name = "Newer", updatedAt = it.updatedAt.plusMillis(1)) else it }
        val backup = read(Uri.fromFile(file(newer, BackupHeader(Instant.now(), bodyMassKg = 68.0))), own)
        val copy = copies.listFiles()!!.single()
        RandomAccessFile(copy, "rw").use { it.setLength(copy.length() - 40) }
        backup.confirm()
        until { backup.step != BackupImport.Step.Writing }
        assertEquals(BackupProblem.couldNotRead, assertIs<BackupImport.Step.Refused>(backup.step).problem)
        assertEquals(before, contents(own))
        assertNull(settings.bodyWeightKg)
        assertFalse(copy.exists())
    }

    /// The last row of all is the one the database will not take. The file is still there to
    /// try again with.
    @Test fun aFailedSaveStoresNothingAndCanBeTriedAgain() = runBlocking<Unit> {
        val own = profiles.own
        fill(own, listOf(routine))
        val before = contents(own)
        val database = own.database.openHelper.writableDatabase
        database.execSQL("CREATE TRIGGER full BEFORE INSERT ON CriticalForceRecord BEGIN SELECT RAISE(ABORT, 'full'); END")
        val newer = sample.map { if (it is BackupRoutine) it.copy(updatedAt = it.updatedAt.plusMillis(1)) else it }
        val backup = read(Uri.fromFile(file(newer, BackupHeader(Instant.now(), bodyMassKg = 68.0))), own)
        repeat(2) {
            backup.confirm()
            until { backup.step == BackupImport.Step.Ready }
            assertEquals(BackupProblem.couldNotSave, backup.problem)
            assertEquals(before, contents(own))
        }
        assertNull(settings.bodyWeightKg)
        assertNull(own.templates.saveError, "the sheet says it, and no other screen")

        database.execSQL("DROP TRIGGER full")
        backup.confirm()
        until { backup.step is BackupImport.Step.Done }
        assertNull(backup.problem)
        assertEquals(sample.size, assertNotNull(own.gateway.everything()).forBackup().size)
        assertEquals(68.0, settings.bodyWeightKg)
    }

    @Test fun aFullPhoneIsSaidToBeFull() = runBlocking<Unit> {
        assertTrue(OsConstants.ENOSPC != 0)
        val uri = Uri.parse("content://picked/1")
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            object : InputStream() {
                override fun read(): Int = throw IOException("write failed", ErrnoException("write", OsConstants.ENOSPC))
            }
        }
        assertEquals(BackupProblem.noSpace, assertIs<BackupImport.Step.Refused>(read(uri, profiles.own).step).problem)

        // The file fits and what it holds does not. Once there is room it can be tried again.
        val full = BackupProblem.storing(IllegalStateException(SQLiteFullException("database or disk is full")))
        assertEquals(BackupProblem.noSpace, full)
        assertTrue(full.canTryAgain)
    }

    /// Looked at and closed again, before and after it was read.
    @Test fun aBackupNobodyConfirmsStoresNothing() = runBlocking<Unit> {
        val file = Uri.fromFile(file(sample))
        read(file, profiles.own).close()
        assertEquals(emptyList(), copies.list().orEmpty().toList())
        val early = BackupImport(context, file, profiles.own, "Me", scope)
        early.close()
        early.confirm()
        until { copies.list().orEmpty().isEmpty() }
        assertEquals(emptyList(), assertNotNull(profiles.own.gateway.everything()).forBackup())
    }

    /// A workout saved while an import waits for the database, and one while it holds it.
    @Test fun aSaveDuringAnImportIsKept() = runBlocking<Unit> {
        val own = profiles.own
        val backup = read(Uri.fromFile(file(sample)), own)
        val disk = CompletableDeferred<Unit>()
        scope.launch { own.gateway.write { disk.await() } }
        backup.confirm()
        backup.close()
        assertEquals(BackupImport.Step.Writing, backup.step, "closing does nothing to it now")
        scope.launch { own.templates.recordLoggedSession(SessionKind.climbVolume, minutes = 60) }
        disk.complete(Unit)
        until { backup.step is BackupImport.Step.Done }
        until { own.templates.climbToday != null }
        assertEquals(sample.size + 1, assertNotNull(own.gateway.everything()).forBackup().size)
    }

    // MARK: - Any file into any history

    private fun BackupRow.shown(): String = if (this is BackupCriticalForce) "$id $criticalForceKg" else toString()

    /// Both sides at random, some of it on both, in any order and cut short at any row: always
    /// the rules, or nothing.
    @Test fun anyFileIntoAnyHistoryKeepsTheRules() = runBlocking<Unit> {
        val random = Random(20261222)
        val maxRow = sample.filterIsInstance<BackupMax>().first()
        val test = sample.filterIsInstance<BackupCriticalForce>().first()
        val everybody = listOf(profiles.own, somebody())
        repeat(24) { round ->
            val world = everybody[round % 2]
            val database = world.database.openHelper.writableDatabase
            listOf("SessionTemplate", "WorkoutLog", "MaxRecord", "CriticalForceRecord").forEach { database.execSQL("DELETE FROM $it") }
            fun rows(marked: String, isFile: Boolean): List<BackupRow> = (0L until 9L).flatMap { n ->
                fun id(kind: Long) = UUID(kind, n * 0x7777777777777777L)
                listOf(
                    routine.copy(id = id(1), name = "$marked $n", sortIndex = random.nextInt(4),
                        createdAt = routine.createdAt.plusMillis(random.nextLong(2)),
                        updatedAt = routine.updatedAt.plusMillis(random.nextLong(3)),
                        remindersEnabled = if (isFile || !world.id.isOwn) isFile else random.nextBoolean()),
                    workout.copy(id = id(2), notes = marked), maxRow.copy(id = id(3), note = marked),
                    test.copy(id = id(4), criticalForceKg = if (isFile) 1.0 else 2.0),
                )
            }.filter { random.nextInt(3) > 0 }
            val ours = rows("ours", isFile = false)
            val theirs = rows("theirs", isFile = true).shuffled(random)
            fill(world, ours)

            val here = ours.associateBy { it.id }
            val taken = theirs.filter { row ->
                val local = here[row.id]
                local == null || (row is BackupRoutine && row.updatedAt > (local as BackupRoutine).updatedAt)
            }
            val last = ours.filterIsInstance<BackupRoutine>().maxOfOrNull { it.sortIndex } ?: -1
            val newRoutines = taken.filterIsInstance<BackupRoutine>().filter { it.id !in here }
                .sortedWith(compareBy({ it.sortIndex }, { it.createdAt }, { it.id.toString() }))
            val expected = here + taken.associate { row ->
                val local = here[row.id]
                row.id to when {
                    row !is BackupRoutine -> row
                    local is BackupRoutine -> row.copy(sortIndex = local.sortIndex, remindersEnabled = local.remindersEnabled)
                    else -> row.copy(sortIndex = last + 1 + newRoutines.indexOf(row), remindersEnabled = false)
                }
            }
            suspend fun stored() = assertNotNull(world.gateway.everything()).forBackup().map { it.shown() }.toSet()
            val before = stored()

            // First with a database that gives up at one of the rows it is asked to take.
            val stop = taken.filterNot { it is BackupRoutine }.randomOrNull(random)
            if (stop != null) {
                listOf("WorkoutLog", "MaxRecord", "CriticalForceRecord").forEach { table ->
                    database.execSQL("CREATE TRIGGER stop$table BEFORE INSERT ON $table WHEN NEW.id = '${stop.id.toString().uppercase()}' " +
                        "BEGIN SELECT RAISE(ABORT, 'full'); END")
                }
                val failed = read(Uri.fromFile(file(theirs)), world)
                failed.confirm()
                until { failed.step != BackupImport.Step.Writing }
                assertEquals(BackupProblem.couldNotSave, failed.problem, "round $round")
                assertEquals(before, stored(), "round $round")
                failed.close()
                listOf("WorkoutLog", "MaxRecord", "CriticalForceRecord").forEach { database.execSQL("DROP TRIGGER stop$it") }
            }

            val outcome = bring(file(theirs), world)
            assertEquals(expected.values.map { it.shown() }.toSet(), stored(), "round $round")
            assertEquals(taken.size to theirs.size - taken.size, outcome.added.total to outcome.alreadyHere, "round $round")
            assertEquals(BackupTransfer.Outcome(BackupCounts(), theirs.size), bring(file(theirs), world), "round $round")
            assertEquals(expected.values.map { it.shown() }.toSet(), stored(), "round $round, twice")
        }
    }

    // MARK: - A long history

    /// `count` sessions of `pulls` pulls each, two a day into the past.
    private fun history(count: Int, pulls: Int): List<BackupRow> {
        val plan = RoutineDraft.starter.plan.executable
        val slots = PlanMath.sequence(plan).take(pulls)
        val planData = assertNotNull(BlobCodec.encode(plan))
        return List(count) { index ->
            val day = DayStamp.today() - index / 2
            val started = day.startOfDay().toInstant().plusSeconds(if (index % 2 == 0) 19 * 3600 else 8 * 3600)
                .coerceAtMost(Instant.now())
            workout.copy(
                id = UUID.randomUUID(), startedAt = started, finishedAt = started.plusSeconds(1260), dayKey = day.raw,
                planData = planData,
                resultsData = assertNotNull(BlobCodec.encodeAll(slots.mapIndexed { at, slot ->
                    RepSummary(
                        setIndex = slot.setIndex, repIndex = slot.repIndex, side = slot.side, grip = slot.grip,
                        targetSeconds = slot.holdSeconds, heldSeconds = slot.holdSeconds + 0.0123,
                        peakKg = 21.37 + index % 40 / 7.0, avgKg = 19.11 + at / 13.0, outcome = RepOutcome.completed,
                        startedElapsedSeconds = at * 31.007, endedElapsedSeconds = at * 31.007 + 10.0123,
                    )
                })),
            )
        }
    }

    @Test fun fourThousandWorkoutsComeInWithoutTheMainThread() = runBlocking<Unit> {
        val own = profiles.own
        val picked = file(history(4_000, pulls = 6))
        val onMain = AtomicBoolean()
        val uri = Uri.parse("content://picked/1")
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            object : FilterInputStream(picked.inputStream()) {
                override fun read(bytes: ByteArray, from: Int, count: Int): Int {
                    if (Looper.myLooper() == Looper.getMainLooper()) onMain.set(true)
                    return super.read(bytes, from, count)
                }
            }
        }
        val start = TimeSource.Monotonic.markNow()
        val backup = read(uri, own)
        val checked = start.elapsedNow()
        assertEquals(BackupImport.Step.Ready, backup.step)
        backup.confirm()
        until { backup.step != BackupImport.Step.Writing }
        val stored = start.elapsedNow() - checked
        assertEquals(BackupCounts(workouts = 4_000), assertIs<BackupImport.Step.Done>(backup.step).outcome.added)
        assertFalse(onMain.get())

        val again = read(uri, own)
        val before = start.elapsedNow()
        again.confirm()
        until { again.step != BackupImport.Step.Writing }
        assertEquals(4_000, assertIs<BackupImport.Step.Done>(again.step).outcome.alreadyHere)
        println("Backup timing: ${picked.length() / 1024} KB, check $checked, store $stored, " +
            "again ${start.elapsedNow() - before}")
        // Several times what it takes, for a machine that is busy with something else.
        assertTrue(checked + stored < 30.seconds, "$checked, $stored")
    }

    /// The longest line the format allows. A row Android could store and never read back would
    /// take the whole history with it.
    /// Whatever a gauge may report, a backup takes: one wild reading must not cost the session.
    @Test fun aBackupTakesEveryReadingAGaugeMayGive() =
        assertEquals(DeviceStore.maxAcceptedKilograms, BackupFormat.maxKg)

    @Test fun theLargestWorkoutCanBeReadBack() = runBlocking<Unit> {
        fun large(pulls: Int) = workout.copy(resultsData = List(pulls) { workout.resultsData.removeSurrounding("[", "]") }
            .joinToString(",", "[", "]"))
        fun line(pulls: Int) = BackupWriter(BackupHeader(Instant.now())).line(large(pulls))
        var pulls = 1
        while (line(pulls + 16) != null) pulls += 16
        val row = large(pulls)
        assertTrue(assertNotNull(line(pulls)).size > BackupFormat.maxLineBytes * 9 / 10, "$pulls")
        assertEquals(1, bring(file(listOf(row)), profiles.own).added.workouts)
        assertEquals(row.toEntity(), profiles.own.database.logs().all().single())
    }
}
