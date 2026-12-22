// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.settings

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import run.nuri.getagrip.engine.BackupFormat
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.store.BackupExport
import run.nuri.getagrip.ui.LocalExtraName
import run.nuri.getagrip.ui.LocalProfiles
import run.nuri.getagrip.ui.components.CapsLabel
import run.nuri.getagrip.ui.components.TextButton
import run.nuri.getagrip.ui.history.exportFileName
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.InstrumentSurface
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.theme.Metrics
import java.time.LocalDate

/// The training of whoever is on screen as a file. The system's own screens say where it goes
/// and which one comes in, so the app needs no permission for either.
@Composable
internal fun BackupCard(exporting: BackupExport.Step?, onExport: (Uri) -> Unit, onImport: (Uri) -> Unit) {
    val extraName = LocalExtraName.current
    val focus = LocalFocusManager.current
    /// One of the system's screens is on its way up: a second tap would put another over it.
    var isPicking by remember { mutableStateOf(false) }
    /// What to say on a phone that has no such screen.
    var noPicker by remember { mutableStateOf<String?>(null) }

    // As plain bytes: for a type it knows, the system would put its own ending on the name.
    val saving = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        isPicking = false
        it?.let(onExport)
    }
    // Any file: what another phone or a chat app calls a backup is not for us to guess, and
    // the first line says what it is.
    val opening = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        isPicking = false
        it?.let(onImport)
    }

    fun <Input> ManagedActivityResultLauncher<Input, *>.pick(input: Input, otherwise: String) {
        if (isPicking) return
        // A body weight still being typed is kept when its field lets go, and is in the file.
        focus.clearFocus()
        isPicking = true
        try {
            launch(input)
        } catch (_: ActivityNotFoundException) {
            isPicking = false
            noPicker = otherwise
        }
    }

    InstrumentSurface(shape = RoundedCornerShape(Metrics.radiusCard), color = LocalGripPalette.current.card,
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CapsLabel(extraName ?: tr("Your data"))
            val isWriting = exporting == BackupExport.Step.Writing
            val isSaved = exporting == BackupExport.Step.Saved
            val said = when {
                isWriting -> tr("Preparing export…")
                isSaved -> tr("Done")
                else -> null
            }
            CardRow(
                tr("Export a backup"),
                if (isSaved) Icons.Outlined.Check else Icons.Outlined.FileUpload,
                Modifier.testTag("backup.export").semantics { said?.let { stateDescription = it } },
                isBusy = isWriting,
            ) {
                val name = exportFileName("get-a-grip-backup-${LocalDate.now()}.${BackupFormat.fileExtension}", extraName)
                saving.pick(name, otherwise = L10n.tr("Couldn't save. Try again."))
            }
            CardRow(tr("Import a backup"), Icons.Outlined.FileDownload, Modifier.testTag("backup.import")) {
                opening.pick(arrayOf("*/*"), otherwise = L10n.tr("Couldn't import"))
            }
            if ((LocalProfiles.current?.people?.size ?: 1) > 1) {
                Text(tr("One file per profile."), style = MaterialTheme.typography.bodySmall,
                    color = LocalGripPalette.current.inkTertiary)
            }
        }
    }

    noPicker?.let { BackupAlert(title = it, onClose = { noPicker = null }) }
}

/// What the last export left to say. At the root, because another tab may be up by then.
@Composable
internal fun BackupExportAlert(export: BackupExport?) {
    when (val step = export?.step) {
        is BackupExport.Step.LeftOut ->
            BackupAlert(tr("Export a backup"), tr("Skipped: %d", step.rows), export::acknowledge)
        BackupExport.Step.Failed -> BackupAlert(tr("Couldn't save. Try again."), onClose = export::acknowledge)
        else -> Unit
    }
}

@Composable
private fun BackupAlert(title: String, message: String? = null, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = message?.let { { Text(it) } },
        confirmButton = { TextButton(onClick = onClose) { Text(tr("OK")) } },
        containerColor = LocalGripPalette.current.card,
    )
}
