// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.
package run.nuri.getagrip.ui.maxes

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.store.LocalTemplateStore
import run.nuri.getagrip.ui.components.*
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.theme.Metrics
import run.nuri.getagrip.ui.theme.readablePageWidth

/** Hosted above the measurement route so cancellation returns to the same chosen grip. */
class NewMaxDraft(seed: GripSpec = GripSpec()) {
    var grip by mutableStateOf(seed)
}

@Composable
fun NewMaxSheet(
    draft: NewMaxDraft,
    onMeasure: (GripSpec, Side, Int) -> Unit,
    onEnter: (GripSpec) -> Unit,
    onShared: (GripSpec) -> Unit,
    onClose: () -> Unit,
) {
    val palette = LocalGripPalette.current
    val templates = LocalTemplateStore.current
    val haptics = LocalHapticFeedback.current
    var menuOpen by remember { mutableStateOf(false) }
    /// Measure asks one question first: one hand at a time, or both together.
    var choosingMode by remember { mutableStateOf(false) }
    MaxesFlowScaffold(title = tr("New max"), onClose = onClose, actions = {
        Box {
            IconButton(onClick = { menuOpen = true }, modifier = Modifier.testTag("newMax.options")) {
                Icon(Icons.Filled.MoreVert, tr("More max options"))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text(tr("One value for both hands")) }, onClick = {
                    menuOpen = false; onShared(draft.grip)
                })
            }
        }
    }, bottomBar = {
        // Fixed, so neither way to record the max hides under the fold. The keyboard covers it.
        val measure = tr("Measure on the gauge")
        val enter = tr("Enter by hand")
        Box(Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.exclude(WindowInsets.ime)
                .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .readablePageWidth()
            .padding(horizontal = Metrics.hPadding).padding(top = 10.dp, bottom = 6.dp)) {
            AdaptiveActionRow(listOf(listOf(measure), listOf(enter))) { index, cell ->
                if (index == 0) {
                    PrimaryButton(measure, modifier = cell.testTag("newMax.measure")) { choosingMode = true }
                } else {
                    SecondaryButton(enter, modifier = cell.testTag("newMax.enter")) { onEnter(draft.grip) }
                }
            }
        }
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().readablePageWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Metrics.hPadding, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FingerGlyph(draft.grip.fingers, position = draft.grip.position, dot = 18.dp, gap = 7.dp)
                Text(draft.grip.displayName, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold, color = palette.inkPrimary, textAlign = TextAlign.Center)
            }
            if (templates.recentGrips.isNotEmpty()) {
                // The SUGGESTIONS for a new max (Nuri, 2026-10-04; iOS twin): Benchmarks no longer
                // lists untested routine grips as cards, so they lead here — no max yet first.
                val tested = templates.currentMaxes.values.mapTo(HashSet()) { it.gripKey }
                val suggested = templates.recentGrips.filter { it.key !in tested } +
                    templates.recentGrips.filter { it.key in tested }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CapsLabel(tr("FROM YOUR ROUTINES"))
                    Row(Modifier.horizontalScroll(rememberScrollState()).testTag("newMax.recentGrips"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        suggested.forEach { candidate ->
                            FilterChip(selected = candidate.key == draft.grip.key,
                                label = {
                                    Row(verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.padding(vertical = 8.dp)) {
                                        FingerGlyph(candidate.fingers, position = candidate.position, dot = 6.dp, gap = 3.dp)
                                        Text(candidate.shortName)
                                    }
                                },
                                modifier = Modifier.testTag("newMax.grip.${candidate.key}").semantics {
                                    contentDescription = candidate.spoken
                                    selected = candidate.key == draft.grip.key
                                }, onClick = {
                                if (candidate.key != draft.grip.key) {
                                    draft.grip = candidate
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            })
                        }
                    }
                }
            }
            Column {
                FingerGripControls(draft.grip, PaddingValues(bottom = 20.dp), spacing = 20.dp) { grip ->
                    IntValueRow(title = tr("Edge"), value = grip.edgeMM, range = 4..45,
                        unit = tr("mm"), limit = GripSpec.edgeRange, presets = listOf(6, 10, 20, 30)) {
                        draft.grip = draft.grip.withEdgeMM(it)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        CapsLabel(tr("FINGERS"))
                        FingerPips(grip.fingers, grip.position) { draft.grip = draft.grip.withFingers(it) }
                    }
                }
                PositionChipRow(tr("GRIP"), draft.grip, rememberUsedExercises()) { draft.grip = it }
            }
        }
    }
    if (choosingMode) {
        MaxMeasureChooser(
            grip = draft.grip,
            initialSeconds = templates.missingTimedLength(draft.grip) ?: 0,
            onMax = { side, seconds ->
                choosingMode = false
                onMeasure(draft.grip,
                    if (side == Side.both) side else templates.firstHandToMeasure(draft.grip, seconds), seconds)
            },
            onDismiss = { choosingMode = false },
        )
    }
}
