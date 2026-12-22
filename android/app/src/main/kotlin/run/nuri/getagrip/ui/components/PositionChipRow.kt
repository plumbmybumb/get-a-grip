// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import run.nuri.getagrip.data.CriticalForceRecordEntity
import run.nuri.getagrip.data.MaxRecordEntity
import run.nuri.getagrip.data.SessionTemplateEntity
import run.nuri.getagrip.engine.BlobCodec
import run.nuri.getagrip.engine.GripPosition
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.store.LocalTemplateStore
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.theme.Metrics
import run.nuri.getagrip.ui.theme.Motion
import run.nuri.getagrip.ui.theme.rememberReduceMotion
import java.time.Instant

/// How the hand is set, then the exercises this person has named. The heading carries
/// "Other exercise…", which names one.
///
/// Every place that builds a grip uses this row, and keeps its edge and finger controls in
/// `FingerGripControls`. It hands back the whole grip rather than its position, because an
/// exercise keeps no edge and no fingers for the way back: see `choose`.
@Composable
fun PositionChipRow(
    /// The caps line above the chips: GRIP, or POSITION where a GRIP heading is already there.
    heading: String,
    grip: GripSpec,
    /// `rememberUsedExercises`, from whoever has the store.
    exercises: List<GripPosition>,
    modifier: Modifier = Modifier,
    onChange: (GripSpec) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    /// The last finger grip, whose edge and fingers come back when an exercise is left. Not
    /// kept in `choose`: a rail of whole grips beside this row can pick an exercise too.
    var hand by rememberSaveable(stateSaver = GripSaver) { mutableStateOf(grip) }
    SideEffect { if (!grip.position.isExercise) hand = grip }
    /// Names typed here stay on offer after another chip is tried.
    var typed by rememberSaveable { mutableStateOf(listOf<String>()) }
    var naming by rememberSaveable { mutableStateOf(false) }

    /// A position from a newer build still gets a (selected) chip — why `GripPosition` is an
    /// open value class. Dropping it would silently rewrite the set.
    val options = (GripPosition.known + exercises + typed.map(::GripPosition) + grip.position).distinct()

    fun choose(position: GripPosition) {
        if (position == grip.position) return
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        onChange(hand.withPosition(position))
    }

    Column(modifier) {
        PositionHeader(heading) { naming = true }
        ChipGrid(
            base = 3,
            content = options.map { position ->
                { cell -> Chip(position.name, position == grip.position, cell) { choose(position) } }
            },
        )
        if (grip.position == GripPosition.fingerCurl) {
            Text(
                tr("Start in half crimp and curl your fingers into the edge."),
                style = MaterialTheme.typography.bodySmall,
                color = LocalGripPalette.current.inkSecondary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
    if (naming) {
        ExerciseNameDialog(onDismiss = { naming = false }) { exercise ->
            naming = false
            typed = typed + exercise.rawValue
            choose(exercise)
        }
    }
}

/// The choice is drawn like `HandsHeader`'s, and ends where the first row of chips begins.
/// Large text gives it a line of its own, where both words keep their size.
@Composable
private fun PositionHeader(heading: String, onOther: () -> Unit) {
    val stacked = LocalDensity.current.fontScale >= 1.5f
    val other: @Composable () -> Unit = {
        TextButton(
            onClick = onOther,
            contentPadding = if (stacked) PaddingValues(0.dp) else ButtonDefaults.TextButtonContentPadding,
            modifier = Modifier.heightIn(min = 44.dp).testTag("grip.other"),
        ) {
            Text(
                tr("Other exercise…"),
                style = MaterialTheme.typography.bodyMedium,
                color = LocalGripPalette.current.graphite,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
    if (stacked) {
        CapsLabel(heading)
        other()
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CapsLabel(heading, Modifier.weight(1f))
            other()
        }
    }
}

private val GripSaver: Saver<GripSpec, String> = Saver(
    save = { BlobCodec.encode(it) },
    restore = { text -> BlobCodec.decode(text) { GripSpec.fromJson(it) } },
)

/// The grip changes only once there is a name to change it to: Save waits for one.
///
/// Drawn in the THEME's colours, never `LocalGripPalette`'s: the grip panel is dark whatever the
/// window is, and this is a window of its own.
@Composable
private fun ExerciseNameDialog(onDismiss: () -> Unit, onSave: (GripPosition) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val exercise = GripPosition.exercise(text)
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Exercise name")) },
        text = {
            // Asked in here, once this window has the focus: from outside, the field is not
            // there yet, and before it, no keyboard comes up.
            val window = LocalWindowInfo.current
            LaunchedEffect(window.isWindowFocused) { if (window.isWindowFocused) focus.requestFocus() }
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { exercise?.let(onSave) }),
                shape = RoundedCornerShape(Metrics.radiusInner),
                modifier = Modifier.fillMaxWidth().focusRequester(focus)
                    .semantics { contentDescription = L10n.tr("Exercise name") },
            )
        },
        confirmButton = {
            TextButton(onClick = { exercise?.let(onSave) }, enabled = exercise != null) { Text(tr("Save")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
    )
}

/// The controls a finger grip has and an exercise does not: its edge and its fingers.
///
/// `padding` belongs to them, so nothing jumps by a gap once they are gone.
@Composable
fun FingerGripControls(
    grip: GripSpec,
    padding: PaddingValues,
    spacing: Dp,
    controls: @Composable ColumnScope.(GripSpec) -> Unit,
) {
    val reduceMotion = rememberReduceMotion()
    val isExercise = grip.position.isExercise
    /// Drawn on the way out, when the grip itself has neither any more.
    var hand by remember { mutableStateOf(grip) }
    SideEffect { if (!isExercise) hand = grip }
    AnimatedVisibility(
        visible = !isExercise,
        enter = expandVertically(Motion.state(reduceMotion)) + fadeIn(Motion.state(reduceMotion)),
        exit = shrinkVertically(Motion.state(reduceMotion)) + fadeOut(Motion.state(reduceMotion)),
    ) {
        Column(Modifier.padding(padding), verticalArrangement = Arrangement.spacedBy(spacing)) {
            controls(if (isExercise) hand else grip)
        }
    }
}

/// The exercises the person on screen has named, for `PositionChipRow`.
///
/// Read when the store's rows change, never as the grip does: a set's own exercise moving to
/// the front of the row would move the chips from under the finger choosing between them.
@Composable
fun rememberUsedExercises(alsoUsed: List<GripPosition> = emptyList()): List<GripPosition> {
    val templates = LocalTemplateStore.current
    val routines = templates.routines
    val maxes = templates.newestMaxes
    val tests = templates.criticalForceRecords
    return remember(routines, maxes, tests) { usedExercises(routines, maxes.values, tests, alsoUsed) }
}

/// Newest first, derived from the rows that use one and never a list of its own, so there is
/// nothing to keep or clean up. Twelve at most: a row of chips, not a library.
///
/// `alsoUsed` is the routine being edited: unsaved, so no row has its exercises yet, and they
/// come first.
internal fun usedExercises(
    routines: List<SessionTemplateEntity>,
    maxes: Collection<MaxRecordEntity>,
    tests: List<CriticalForceRecordEntity>,
    alsoUsed: List<GripPosition> = emptyList(),
): List<GripPosition> {
    val lastUsed = HashMap<GripPosition, Instant>()
    fun note(position: GripPosition, at: Instant) {
        if (position.hasCleanName) lastUsed.merge(position, at, ::maxOf)
    }
    for (position in alsoUsed) note(position, Instant.MAX)
    for (routine in routines) for (set in routine.sets) note(set.grip.position, routine.updatedAt)
    for (record in maxes) note(GripPosition(record.positionRaw), record.recordedAt)
    for (test in tests) note(GripPosition(test.positionRaw), test.recordedAt)
    return lastUsed.entries
        .sortedWith(compareByDescending<Map.Entry<GripPosition, Instant>> { it.value }.thenBy { it.key.rawValue })
        .take(12)
        .map { it.key }
}
