// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.today

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.UUID
import kotlinx.coroutines.launch
import run.nuri.getagrip.store.Profiles
import run.nuri.getagrip.engine.RoutineSummary
import run.nuri.getagrip.store.LocalTemplateStore
import run.nuri.getagrip.ui.components.PrimaryButton
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.theme.Metrics

/// Which routines to copy: a tap ticks one, and Copy adds the ticked ones.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CopyRoutinesSheet(
    sources: List<Profiles.RoutineSource>,
    /// The first routine copied, for Today to turn to.
    onCopied: (UUID) -> Unit = {},
    onClose: () -> Unit,
) {
    val palette = LocalGripPalette.current
    val templates = LocalTemplateStore.current
    val scope = rememberCoroutineScope()
    // By place in the list: two people can hold the same routine under one id, once a backup
    // has been imported twice.
    val routines = remember(sources) { sources.flatMap { it.routines } }
    val summaries = remember(routines) { routines.map { RoutineSummary.previewing(it) } }
    // With only one there is nothing to choose.
    var picked by remember(routines) { mutableStateOf(if (routines.size == 1) setOf(0) else emptySet()) }
    var saveFailed by remember { mutableStateOf(false) }
    /// A second tap inside the write would copy them again.
    var copying by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.field,
        shape = RoundedCornerShape(topStart = Metrics.radiusSheet, topEnd = Metrics.radiusSheet),
    ) {
        Column(
            Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Metrics.hPadding)
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                tr("Copy routines"),
                style = MaterialTheme.typography.titleLarge,
                color = palette.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )
            if (sources.isEmpty()) {
                Text(
                    tr("No routines to copy yet."),
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.inkSecondary,
                    modifier = Modifier.padding(bottom = 24.dp),
                )
            }
            var first = 0
            sources.forEach { source ->
                val start = first
                first += source.routines.size
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        source.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.inkSecondary,
                        modifier = Modifier.padding(start = 16.dp).semantics { heading() },
                    )
                    Surface(
                        shape = RoundedCornerShape(Metrics.radiusCard),
                        color = palette.card,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column {
                            source.routines.indices.forEach { offset ->
                                val index = start + offset
                                RoutineRow(summaries[index], index, picked = index in picked) {
                                    picked = if (index in picked) picked - index else picked + index
                                }
                            }
                        }
                    }
                }
            }
        }

        if (sources.isNotEmpty()) Column(
            Modifier.fillMaxWidth().padding(horizontal = Metrics.hPadding).padding(top = 10.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (saveFailed) {
                Text(
                    tr("Couldn't save. Try again."),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.alarm,
                )
            }
            PrimaryButton(
                tr("Copy"),
                modifier = Modifier.testTag("copyRoutines.copy"),
                icon = Icons.Outlined.ContentCopy,
                enabled = picked.isNotEmpty() && !copying,
            ) {
                if (copying) return@PrimaryButton
                copying = true
                scope.launch {
                    try {
                        val copied = templates.addCopies(routines.filterIndexed { index, _ -> index in picked })
                        if (copied != null) {
                            onCopied(copied)
                            onClose()
                        } else {
                            // Said here, so the app-wide message does not say it a second time.
                            saveFailed = true
                            templates.saveError = null
                        }
                    } finally {
                        copying = false
                    }
                }
            }
        }
    }
}

@Composable
private fun RoutineRow(summary: RoutineSummary, index: Int, picked: Boolean, onToggle: () -> Unit) {
    val palette = LocalGripPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Metrics.radiusInner))
            .toggleable(value = picked, role = Role.Checkbox) { onToggle() }
            .heightIn(min = Metrics.controlMinHeight)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("copyRoutines.row.$index"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (picked) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (picked) palette.bleu else palette.inkTertiary,
            modifier = Modifier.size(24.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                summary.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = palette.inkPrimary,
            )
            Text(
                summary.metaLine,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = palette.inkSecondary,
            )
        }
    }
}
