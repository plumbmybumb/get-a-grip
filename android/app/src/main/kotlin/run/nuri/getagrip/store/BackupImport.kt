// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.store

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import run.nuri.getagrip.data.storedNow
import run.nuri.getagrip.engine.BackupHeader
import java.io.IOException

/// One backup on its way in, from the picked file to the last word about it.
///
/// Its work runs on the stores' scope and not on the sheet that shows it: once confirmed, an
/// import runs to its end whatever becomes of the screen, and always into whoever it was
/// confirmed for.
@Stable
class BackupImport internal constructor(
    context: Context,
    picked: Uri,
    private val world: ProfileWorld,
    /// Who receives it. Null while there is only you, and nobody to tell apart.
    val receiver: String?,
    private val scope: CoroutineScope,
    /// You, and you never gave yourself a name to put in a sentence.
    val isYours: Boolean = false,
) {
    sealed interface Step {
        data object Reading : Step
        data object Ready : Step
        data object Writing : Step
        class Done internal constructor(internal val outcome: BackupTransfer.Outcome) : Step
        data class Refused(val problem: BackupProblem) : Step
    }

    var step: Step by mutableStateOf(Step.Reading)
        private set

    internal var backup: BackupTransfer.Checked? by mutableStateOf(null)
        private set

    /// Why the last try stored nothing, while another one may.
    var problem: BackupProblem? by mutableStateOf(null)
        private set

    /// Yours came in without them. Nobody else has any here to miss.
    val leftRemindersOff: Boolean
        get() = world.id.isOwn && ((step as? Step.Done)?.outcome?.newWithReminders ?: 0) > 0

    private val copy = BackupTransfer.newCopy(context)
    private val reading: Job = scope.launch {
        step = try {
            backup = BackupTransfer.check(context, picked, copy)
            Step.Ready
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Step.Refused(BackupProblem.reading(error))
        }
    }

    /// The confirm button.
    fun confirm() {
        val backup = backup?.takeIf { step == Step.Ready } ?: return
        problem = null
        step = Step.Writing
        scope.launch {
            step = try {
                val outcome = BackupTransfer.store(backup, world.templates)
                if (world.settings.bodyWeightKg == null) {
                    backup.header.bodyMassKg?.let(world.settings::setBodyWeightKg)
                }
                world.historyFeed.refresh()
                copy.delete()
                Step.Done(outcome)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val why = BackupProblem.storing(error)
                if (why == BackupProblem.couldNotSave) {
                    problem = why
                    Step.Ready
                } else {
                    copy.delete()
                    Step.Refused(why)
                }
            }
        }
    }

    /// The sheet is going. Nothing happens to an import that has begun to write.
    fun close() {
        if (step == Step.Writing) return
        reading.cancel()
        copy.delete()
    }
}

/// One backup on its way out, into the file the system's own screen has just made. On the
/// stores' scope too: a rotation or another tab must not cut the file short.
@Stable
class BackupExport internal constructor(
    context: Context,
    file: Uri,
    world: ProfileWorld,
    /// Null for somebody who was never renamed: the file then goes by its date.
    givenName: String?,
    scope: CoroutineScope,
) {
    sealed interface Step {
        data object Writing : Step
        /// For as long as the row says so.
        data object Saved : Step
        data class LeftOut(val rows: Int) : Step
        data object Failed : Step
        data object Over : Step
    }

    var step: Step by mutableStateOf(Step.Writing)
        private set

    init {
        scope.launch {
            val header = BackupHeader(storedNow(), givenName, world.settings.bodyWeightKg)
            val resolver = context.contentResolver
            var isOpen = false
            step = try {
                val leftOut = BackupTransfer.export(world.gateway, header) {
                    // Truncated: the file may be one they chose to replace, and longer.
                    val stream = resolver.openOutputStream(file, "wt") ?: throw IOException("no such file")
                    stream.also { isOpen = true }
                }
                if (leftOut > 0) Step.LeftOut(leftOut) else Step.Saved
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Half a backup is worth nothing, and looks like one.
                if (isOpen) withContext(Dispatchers.IO) {
                    runCatching { DocumentsContract.deleteDocument(resolver, file) }
                }
                Step.Failed
            }
            if (step == Step.Saved) {
                delay(SAID_FOR_MILLIS)
                step = Step.Over
            }
        }
    }

    /// What went wrong has been read.
    fun acknowledge() {
        step = Step.Over
    }

    private companion object {
        const val SAID_FOR_MILLIS = 2_000L
    }
}
