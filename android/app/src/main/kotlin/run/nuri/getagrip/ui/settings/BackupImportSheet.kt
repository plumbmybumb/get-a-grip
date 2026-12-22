// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import run.nuri.getagrip.engine.BackupCounts
import run.nuri.getagrip.engine.BackupHeader
import run.nuri.getagrip.store.BackupImport
import run.nuri.getagrip.store.BackupImport.Step
import run.nuri.getagrip.ui.components.PrimaryButton
import run.nuri.getagrip.ui.components.SecondaryButton
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.InstrumentSurface
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.theme.Metrics
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/// What is in a backup and who is about to receive it, before anything is stored, and
/// afterwards what became of it.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BackupImportSheet(backup: BackupImport, onClose: () -> Unit) {
    val palette = LocalGripPalette.current
    val haptics = LocalHapticFeedback.current
    val step = backup.step
    // From the confirm tap to the last word there is no way out: not a drag or a tap beside it,
    // which ask here, and not Back, which does not ask and is held below.
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = remember(backup) { { it != SheetValue.Hidden || backup.step != Step.Writing } },
    )
    LaunchedEffect(step is Step.Done) {
        if (step is Step.Done) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
    }

    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = sheetState,
        containerColor = palette.field,
    ) {
        BackHandler(enabled = step == Step.Writing) {}
        Column(
            Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = Metrics.hPadding).padding(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(tr("Import a backup"), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge, color = palette.inkPrimary)
            Card(backup)
            backup.problem?.let {
                Text(it.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, color = palette.alarm)
            }
        }
        // The answer stays under the card, however long that is.
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Metrics.hPadding).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (step) {
                Step.Reading, Step.Ready, Step.Writing -> {
                    if (step == Step.Ready) {
                        PrimaryButton(backup.receiver?.let { if (backup.isYours) tr("Import into my profile") else tr("Import into %s", it) } ?: tr("Import"), onClick = {
                            // Not from a sheet already on its way out: it would write unseen.
                            if (sheetState.targetValue != SheetValue.Hidden) backup.confirm()
                        })
                    } else if (step == Step.Writing) {
                        Waiting()
                    }
                    SecondaryButton(tr("Cancel"), Modifier.fillMaxWidth(), enabled = step != Step.Writing, onClick = onClose)
                }
                is Step.Done -> PrimaryButton(tr("Done"), onClick = onClose)
                is Step.Refused -> PrimaryButton(tr("Close"), onClick = onClose)
            }
        }
    }
}

@Composable
private fun Card(backup: BackupImport) {
    val step = backup.step
    if (step == Step.Reading) return Waiting()
    InstrumentSurface(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val file = backup.backup
            if (step is Step.Refused) {
                Title(tr("Couldn't import"))
                Line(step.problem.message)
            } else if (file != null) {
                Title(nameOf(file.header), isDone = step is Step.Done)
                if (step is Step.Done) {
                    Line(counts(step.outcome.added), Modifier.testTag("backup.counts"))
                    if (step.outcome.alreadyHere > 0) Line(tr("Already here: %d", step.outcome.alreadyHere))
                } else {
                    Line(counts(file.counts), Modifier.testTag("backup.counts"))
                    if (file.updates > 0) Line(tr("Updates routines you have: %d", file.updates))
                    if (file.isFromNewerApp) Line(tr("From a newer Get a Grip. Update the app first to keep everything."))
                }
                if (file.skipped > 0) Line(tr("Skipped: %d", file.skipped))
                if (backup.leftRemindersOff) Line(tr("Reminders are off for the new routines."))
            }
        }
    }
}

/// Without a name, a backup is known by its day.
@Composable
private fun nameOf(header: BackupHeader): String = header.profileName?.let { tr("Backup of %s", it) }
    ?: tr("Backup from %s", header.exportedAt.atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(Locale.getDefault())))

@Composable
private fun counts(counts: BackupCounts): String = tr("Routines: %d · Workouts: %d · Maxes: %d · Tests: %d",
    counts.routines, counts.workouts, counts.maxes, counts.criticalForces)

@Composable
private fun Title(text: String, isDone: Boolean = false) {
    val ink = LocalGripPalette.current.inkPrimary
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (isDone) Icon(Icons.Outlined.Check, contentDescription = tr("Done"), tint = ink)
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = ink)
    }
}

@Composable
private fun Line(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = LocalGripPalette.current.inkSecondary,
        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"))
}

/// As tall as the button it stands in for, so the sheet keeps its height.
@Composable
private fun Waiting() {
    Box(Modifier.fillMaxWidth().heightIn(min = Metrics.buttonHeight), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = LocalGripPalette.current.graphite)
    }
}
