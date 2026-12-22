// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.store

import android.content.Context
import android.database.sqlite.SQLiteFullException
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import run.nuri.getagrip.data.forBackup
import run.nuri.getagrip.data.toEntity
import run.nuri.getagrip.engine.BackupCounts
import run.nuri.getagrip.engine.BackupCriticalForce
import run.nuri.getagrip.engine.BackupFormat
import run.nuri.getagrip.engine.BackupHeader
import run.nuri.getagrip.engine.BackupMax
import run.nuri.getagrip.engine.BackupReader
import run.nuri.getagrip.engine.BackupRefusal
import run.nuri.getagrip.engine.BackupRoutine
import run.nuri.getagrip.engine.BackupRow
import run.nuri.getagrip.engine.BackupWorkout
import run.nuri.getagrip.engine.BackupWriter
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.ui.history.ShareCache
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.util.UUID

/// One person's data out to a backup, and a backup into one person's data. Off the main
/// thread throughout.
internal object BackupTransfer {

    // MARK: - Out

    /// Returns how many rows could not go in. Say so.
    ///
    /// Everything is read before the file is opened: when the database cannot be read, a file
    /// somebody chose to replace is still the one they had.
    suspend fun export(gateway: StoreGateway, header: BackupHeader, open: () -> OutputStream): Int {
        val stored = gateway.everything() ?: throw IOException("the database could not be read")
        return withContext(Dispatchers.IO) {
            val rows = stored.forBackup()
            val writer = BackupWriter(header)
            open().buffered().use { out ->
                out.write(writer.firstLine)
                for (row in rows) writer.line(row)?.let(out::write)
                out.write(writer.lastLine)
            }
            writer.leftOut
        }
    }

    /// Into the document the system's screen gave us, which may be last week's backup and is
    /// empty the moment it is opened: whole in a file of ours first, and copied from there.
    suspend fun export(context: Context, gateway: StoreGateway, header: BackupHeader, to: Uri): Int =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val draft = File(File(context.cacheDir, OUT_DIR), UUID.randomUUID().toString())
            // Just made for this, unless it holds something or will not say.
            val isNew = sizeOf(to, context) == 0L
            try {
                val leftOut = export(gateway, header) {
                    draft.parentFile!!.mkdirs()
                    draft.outputStream()
                }
                // Truncated: what was there may be longer.
                val document = resolver.openOutputStream(to, "wt") ?: throw IOException("no such file")
                document.use { out -> draft.inputStream().use { it.copyTo(out) } }
                leftOut
            } catch (error: Throwable) {
                // Half a backup is worth nothing, and looks like one.
                if (isNew) runCatching { DocumentsContract.deleteDocument(resolver, to) }
                throw error
            } finally {
                draft.delete()
            }
        }

    private fun sizeOf(document: Uri, context: Context): Long? = runCatching {
        context.contentResolver.query(document, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
    }.getOrNull()

    private const val IN_DIR = "backup-import"
    private const val OUT_DIR = "backup-export"

    /// Copies a killed run left behind: everything about somebody, readable. `launched` spares
    /// what this run has begun since.
    fun removeLeftovers(context: Context, launched: Long) {
        for (folder in listOf(IN_DIR, OUT_DIR)) {
            ShareCache.purge(File(context.cacheDir, folder), olderThanMillis = 0, now = launched)
        }
    }

    // MARK: - In

    /// A backup of our own copying, read once from end to end: it is whole, and this is what
    /// it holds.
    class Checked(
        val header: BackupHeader,
        val counts: BackupCounts,
        val skipped: Int,
        /// Routines it has a newer version of than ours.
        val updates: Int,
        /// Something in it this version has no place for.
        val isFromNewerApp: Boolean,
        val file: File,
        /// Both readings are dated against it, or the second could refuse what the first took.
        val now: Instant,
    )

    /// Where a backup is copied to. One at a time, and whatever a killed run left goes with
    /// it. Not `ShareCache`'s folder, which is handed to other apps.
    fun newCopy(context: Context): File = File(File(context.cacheDir, IN_DIR), UUID.randomUUID().toString())

    /// Copied first: the picked file can change, move or take its permission back between the
    /// two readings, and one in somebody's cloud comes down once instead of twice.
    suspend fun check(
        context: Context, picked: Uri, file: File, now: Instant = Instant.now(),
        /// When the routines that are here were last changed.
        ours: Map<UUID, Instant> = emptyMap(),
    ): Checked = withContext(Dispatchers.IO) {
        try {
            file.parentFile!!.run { deleteRecursively(); mkdirs() }
            val from = context.contentResolver.openInputStream(picked) ?: throw IOException("no such file")
            from.use { input ->
                file.outputStream().use { output ->
                    val chunk = ByteArray(64 * 1024)
                    var bytes = 0L
                    while (true) {
                        ensureActive()
                        val read = input.read(chunk)
                        if (read < 0) break
                        bytes += read
                        if (bytes > BackupFormat.maxFileBytes) throw BackupRefusal.fileTooLarge
                        output.write(chunk, 0, read)
                    }
                }
            }
            file.inputStream().use { stream ->
                val reader = BackupReader(stream, now)
                var updates = 0
                while (true) {
                    val row = reader.next() ?: break
                    if (row is BackupRoutine && ours[row.id]?.let { BackupFormat.isNewer(row.updatedAt, than = it) } == true) {
                        updates += 1
                    }
                    ensureActive()
                }
                Checked(reader.header, reader.counts, reader.skippedRows, updates, reader.skippedFields > 0, file, now)
            }
        } catch (error: Throwable) {
            file.delete()
            throw error
        }
    }

    data class Outcome(
        /// New here, or a routine that was newer than ours.
        val added: BackupCounts = BackupCounts(),
        val alreadyHere: Int = 0,
    ) {
        /// Of the routines that are new here, not the updated ones, how many had their reminders
        /// on where they came from.
        var newWithReminders: Int = 0
            internal set
    }

    /// By id: what is here stays, except a routine the file has a newer version of. One
    /// transaction, so a run that dies on the way has stored nothing.
    suspend fun store(backup: Checked, into: TemplateStore): Outcome {
        var outcome = Outcome()
        into.takeInBackup { writer ->
            outcome = backup.file.inputStream().use { merge(BackupReader(it, backup.now), writer) }
        }
        return outcome
    }

    private suspend fun merge(reader: BackupReader, writer: StoreWriter): Outcome {
        val ours = checkNotNull(writer.allRoutines()).associateBy { it.id }
        val newRoutines = mutableListOf<BackupRoutine>()
        var added = BackupCounts()
        var alreadyHere = 0
        while (true) {
            val row: BackupRow = reader.next() ?: break
            val isNew = when (row) {
                // Known from the read above, in this same transaction, to be absent or older:
                // the one kind an import may write over.
                is BackupRoutine -> {
                    val here = ours[row.id]
                    if (here == null) {
                        newRoutines.add(row)
                    } else {
                        BackupFormat.isNewer(row.updatedAt, than = here.updatedAt)
                            .also { if (it) writer.putRoutine(row.toEntity(here.sortIndex, here.remindersEnabled)) }
                    }
                }
                is BackupWorkout -> writer.addLog(row.toEntity())
                is BackupMax -> writer.addMax(row.toEntity())
                is BackupCriticalForce -> writer.addCriticalForce(row.toEntity())
            }
            when {
                !isNew -> alreadyHere += 1
                row is BackupRoutine -> added = added.copy(routines = added.routines + 1)
                row is BackupWorkout -> added = added.copy(workouts = added.workouts + 1)
                row is BackupMax -> added = added.copy(maxes = added.maxes + 1)
                else -> added = added.copy(criticalForces = added.criticalForces + 1)
            }
        }
        // After the ones that are here, in the order they had where they came from. Never with
        // their reminders on: they would ring on a second phone, or for somebody who has none.
        val next = (ours.values.maxOfOrNull { it.sortIndex } ?: -1) + 1
        newRoutines
            .sortedWith(compareBy({ it.sortIndex }, { it.createdAt }, { it.id.toString() }))
            .forEachIndexed { index, row -> writer.putRoutine(row.toEntity(next + index, remindersEnabled = false)) }
        return Outcome(added, alreadyHere).apply { newWithReminders = newRoutines.count { it.remindersEnabled } }
    }
}

/// Why nothing was imported.
enum class BackupProblem {
    couldNotRead, needsNewerApp, couldNotSave, noSpace;

    /// With the same file, once something else has changed.
    val canTryAgain: Boolean get() = this == couldNotSave || this == noSpace

    val message: String
        get() = when (this) {
            couldNotRead -> L10n.tr("Couldn't read this backup. Nothing was changed.")
            needsNewerApp -> L10n.tr("This backup needs a newer Get a Grip. Update the app to import it.")
            couldNotSave -> L10n.tr("Couldn't save. Try again.")
            noSpace -> L10n.tr("Not enough free space.")
        }

    companion object {
        /// While the file is all there is: nothing has touched the database yet.
        fun reading(error: Exception): BackupProblem = when {
            isFull(error) -> noSpace
            error is BackupRefusal.newerVersion -> needsNewerApp
            else -> couldNotRead
        }

        /// The second reading and the database at once. Only the file fails with these two.
        fun storing(error: Exception): BackupProblem =
            if (error is BackupRefusal || error is IOException || isFull(error)) reading(error) else couldNotSave

        /// A full phone, whether the file or the database met it.
        private fun isFull(error: Throwable): Boolean = generateSequence(error) { it.cause }.any {
            it is SQLiteFullException || (it as? ErrnoException)?.errno == OsConstants.ENOSPC
        }
    }
}
