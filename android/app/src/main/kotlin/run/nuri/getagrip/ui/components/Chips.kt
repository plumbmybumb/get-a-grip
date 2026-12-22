// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.HandMode
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.theme.Metrics

// The app's ONE selection control, ported from Sources/UI/Components/Chips.swift.
//
// Chips survive only where the choice is CATEGORICAL (position, hand mode, sessions a day,
// ritual-or-whenever). Every QUANTITY moved to `ValueRow` (Nuri, 2026-08-03): nine edge
// chips still cannot express 22 mm.

/// One capsule option.
///
/// Selected is a tonal graphite wash; unselected a hairline capsule with no fill. The
/// asymmetry is load-bearing: fill-vs-outline survives greyscale, Reduce Transparency and
/// colourblindness, where a tint step does not.
///
/// TRANSLATION NOTE: iOS limits glass for re-blur cost across twenty-plus chips; Android has
/// no glass, so the tonal wash IS the surface.
@Composable
fun Chip(
    title: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val palette = LocalGripPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    Surface(
        // Drawn at 44 and SHAPED at 44: the visual IS the target.
        modifier = modifier
            .heightIn(min = chipMinHeight)
            .semantics {
                role = Role.Button
                selected = isSelected
            }
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .pressFeedback(interactionSource),
        shape = CapsuleShape,
        color = if (isSelected) palette.graphite.copy(alpha = 0.20f) else Color.Transparent,
        border = if (isSelected) null else BorderStroke(1.dp, palette.inkTertiary.copy(alpha = 0.35f)),
    ) {
        Row(
            Modifier.padding(horizontal = Metrics.buttonHorizontalPadding, vertical = Metrics.buttonVerticalPadding),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isSelected) palette.inkPrimary else palette.inkSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/// The house hit-target floor; the preset row once sat four points under it and taps read as
/// unregistered. (Not `CHIP_HEIGHT`: `DeviceChip` owns that for its 40 dp drawn pill.)
val chipMinHeight: Dp = 44.dp

// MARK: - Layout

/// The shared chip layout: cells of at least `minimumChipWidth`, sharing the row equally.
///
/// **Chip density is content-driven, never a fixed column count.** A six-column grid
/// squeezed cells to ~48 dp and the edge row read "10…, 12…, 15…, 18…" — four edges made
/// indistinguishable.
///
/// TRANSLATION NOTE: SwiftUI's `LazyVGrid(.adaptive(minimum:))`, laid out eagerly: a handful of
/// chips costs nothing, and a lazy grid inside the builder's scrolling document would need a
/// fixed height.
@Composable
fun ChipGrid(
    base: Int,
    modifier: Modifier = Modifier,
    spacing: Dp = 8.dp,
    /// The last chip takes what is left of the last row, or a row of its own when its words would
    /// not fit there: one more chip never stands alone beside a hole. Then the chip before it
    /// fills its row instead. Chips that all fit on one row simply share it.
    lastFillsRow: Boolean = false,
    content: List<@Composable (Modifier) -> Unit>,
) {
    val minimum = minimumChipWidth(base)
    Layout({ content.forEach { it(Modifier) } }, modifier.fillMaxWidth()) { chips, constraints ->
        val width = constraints.maxWidth
        val gap = spacing.roundToPx()
        // A column goes rather than a word breaking in two ("Personnalis / é"). One endless word
        // somebody typed does not get to undo the grid: two columns stay.
        val word = chips.maxOfOrNull { it.minIntrinsicWidth(Constraints.Infinity) } ?: 0
        val needed = maxOf(minimum, minOf(word, (width - gap) / 2).toDp())
        val fitting = chipColumns(width.toDp(), needed, spacing)
        val even = (width - gap * (chips.size - 1)) / chips.size.coerceAtLeast(1)
        val lastApart = lastFillsRow && chips.isNotEmpty() &&
            (chips.size > fitting || chips.last().maxIntrinsicWidth(Constraints.Infinity) > even)
        val grid = if (lastApart) chips.dropLast(1) else chips
        val columns = balancedColumns(grid.size, fitting)
        // The last row keeps the column WIDTH: chips changing size between lines read as two controls.
        val cell = ((width - gap * (columns - 1)) / columns).coerceAtLeast(0)
        val lines = grid.chunked(columns).map { row -> row.map { it to cell }.toMutableList() }.toMutableList()
        if (lastApart) {
            val last = chips.last()
            // The columns' own right edge: dividing the width can leave a pixel or two after it.
            val full = columns * (cell + gap) - gap
            val left = full - (grid.size % columns) * (cell + gap)
            if (left < full && last.maxIntrinsicWidth(Constraints.Infinity) <= left) {
                lines[lines.lastIndex] += last to left
            } else {
                if (left < full) lines.last().let { row -> row[row.lastIndex] = row.last().first to left + gap + cell }
                lines += mutableListOf(last to full)
            }
        }
        val rows = lines.map { row ->
            val height = row.maxOf { (chip, wide) -> chip.minIntrinsicHeight(wide) }
            row.map { (chip, wide) -> chip.measure(Constraints.fixed(wide, height)) }
        }
        layout(width, rows.sumOf { it.first().height } + gap * (rows.size - 1).coerceAtLeast(0)) {
            var y = 0
            rows.forEach { row ->
                row.forEachIndexed { index, chip -> chip.placeRelative(index * (cell + gap), y) }
                y += row.first().height + gap
            }
        }
    }
}

/// Cells of at least `minimum` that fit. At least one: a phone narrower than a chip still draws it.
internal fun chipColumns(available: Dp, minimum: Dp, spacing: Dp): Int {
    if (available <= 0.dp) return 1
    val n = ((available + spacing).value / (minimum + spacing).value).toInt()
    return maxOf(1, n)
}

/// The fewest rows `maxColumns` allows, then as few columns as fill those rows: four chips
/// that fit three across are drawn two by two, never three and an orphan ("1 2 3" + "4").
internal fun balancedColumns(count: Int, maxColumns: Int): Int {
    if (count <= 0) return 1
    val columns = maxColumns.coerceIn(1, count)
    val rows = (count + columns - 1) / columns
    return (count + rows - 1) / rows
}

/// `base` is the row's column count at standard text: numeric rows (6) want narrow cells,
/// "Half crimp" (3) and "Alternate each pull" (2) wide ones. It sets a MINIMUM width, so the
/// row wraps a chip rather than truncating one.
///
/// TRANSLATION NOTE: iOS steps at `.accessibility1` and `.accessibility3`; font scales 1.3
/// and 1.6 land in the same places.
@Composable
private fun minimumChipWidth(base: Int): Dp {
    val standard: Dp = when {
        base <= 2 -> 150.dp
        base == 3 -> 104.dp
        base <= 5 -> 76.dp
        else -> 56.dp
    }
    val scale = LocalDensity.current.fontScale
    return when {
        scale >= 1.6f -> standard * 2.2f
        scale >= 1.3f -> standard * 1.6f
        else -> standard
    }
}

// MARK: - Whole-number rows

/// A small categorical integer choice, currently sessions per day. Preserve an off-menu
/// stored value as its own chip rather than changing a draft merely by opening it.
@Composable
fun IntChipRow(
    values: List<Int>,
    selection: Int,
    modifier: Modifier = Modifier,
    unit: String = "",
    onSelect: (Int) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    fun label(value: Int) = if (unit.isEmpty()) "$value" else L10n.tr("%d %s", value, unit)
    val drawn = if (values.contains(selection)) values else (values + selection).sorted()
    val longest = drawn.maxOfOrNull { label(it).length } ?: 1
    val density = when {
        longest <= 2 -> 6
        longest <= 4 -> 5
        else -> 4
    }
    ChipGrid(
        base = density,
        modifier = modifier,
        content = drawn.map { value ->
            { cellModifier: Modifier ->
                Chip(label(value), value == selection, cellModifier) {
                    if (value != selection) {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        onSelect(value)
                    }
                }
            }
        },
    )
}

/// How a set is shared between hands.
@Composable
fun HandModeChipRow(
    selection: HandMode,
    modifier: Modifier = Modifier,
    onSelect: (HandMode) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    // Two across at most: "Alternate each pull" cannot be read in a narrow cell.
    ChipGrid(
        base = 2,
        modifier = modifier,
        content = HandMode.pickerCases.map { mode ->
            { cellModifier: Modifier ->
                Chip(mode.displayName, mode == selection.pickerChoice, cellModifier) {
                    if (mode != selection.pickerChoice) {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        onSelect(mode)
                    }
                }
            }
        },
    )
}

@Preview(name = "Chips", showBackground = true, widthDp = 380)
@Composable
private fun ChipsPreview() {
    GetAGripTheme {
        var sessions by remember { mutableStateOf(2) }
        var grip by remember { mutableStateOf(GripSpec()) }
        var hands by remember { mutableStateOf(HandMode.alternateEachRep) }
        Column(
            Modifier.padding(20.dp).width(340.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            CapsLabel(tr("Sessions a day"))
            IntChipRow(listOf(1, 2, 3, 4), sessions) { sessions = it }
            PositionChipRow(tr("GRIP"), grip, emptyList()) { grip = it }
            CapsLabel(tr("HANDS"))
            HandModeChipRow(hands) { hands = it }
        }
    }
}
