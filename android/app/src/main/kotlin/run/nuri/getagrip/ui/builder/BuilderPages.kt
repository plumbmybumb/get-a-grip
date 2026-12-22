// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.builder

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.engine.roundToIntSaturating
import run.nuri.getagrip.ui.components.Chip
import run.nuri.getagrip.ui.components.ChipGrid
import run.nuri.getagrip.ui.components.HouseSegmentedRow
import run.nuri.getagrip.ui.components.IntValueRow
import run.nuri.getagrip.ui.components.ValueControl
import run.nuri.getagrip.ui.components.ValueRow
import run.nuri.getagrip.ui.components.pressFeedback
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.theme.Motion
import run.nuri.getagrip.ui.theme.rememberReduceMotion
import run.nuri.getagrip.ui.units.WeightUnit
import run.nuri.getagrip.ui.units.WeightUnits

/// The builder's three pages, in the order creating walks them.
///
/// ONE builder for creating and editing, as ever: creating walks Back / Next with page dots,
/// editing jumps with a switcher, and everything else is shared.
enum class BuilderPage {
    Rhythm, Sets, Schedule;

    val title: String
        get() = when (this) {
            Rhythm -> L10n.tr("Rhythm")
            Sets -> L10n.tr("Sets")
            Schedule -> L10n.tr("Schedule")
        }

    val next: BuilderPage? get() = entries.getOrNull(ordinal + 1)
    val previous: BuilderPage? get() = entries.getOrNull(ordinal - 1)
}

/// Where you are in the three pages while creating. Not a control: Back and Next are.
@Composable
internal fun BuilderPageDots(current: BuilderPage, modifier: Modifier = Modifier) {
    val palette = LocalGripPalette.current
    val reduceMotion = rememberReduceMotion()
    val spoken = tr("%s, page %d of 3", current.title, current.ordinal + 1)
    Row(
        modifier.clearAndSetSemantics { contentDescription = spoken },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BuilderPage.entries.forEach { page ->
            val active = page == current
            val width by animateDpAsState(if (active) 18.dp else 6.dp, Motion.state(reduceMotion), label = "dot")
            Box(
                Modifier
                    .width(width)
                    .height(6.dp)
                    .background(
                        if (active) palette.graphite else palette.inkTertiary.copy(alpha = 0.45f),
                        CircleShape,
                    ),
            )
        }
    }
}

/// Editing's page switcher: Rhythm · Sets · Schedule, pinned under the top bar.
@Composable
internal fun BuilderPageSwitcher(current: BuilderPage, modifier: Modifier = Modifier, onSelect: (BuilderPage) -> Unit) {
    HouseSegmentedRow(
        labels = BuilderPage.entries.map { it.title },
        selectedIndex = current.ordinal,
        modifier = modifier,
    ) { onSelect(BuilderPage.entries[it]) }
}

/// The load every set follows unless it says otherwise — a percentage of each grip's own max,
/// so one band lands on the right kilograms for every grip at once, or one typed weight for
/// all of them (2026-12-22).
///
/// Shut by default, like `TargetBandRow`: the header states the load. Open, it asks two short
/// questions: what the target is expressed in, then how much.
@Composable
internal fun RoutineTargetRow(
    /// null = none here, but some set carries a target of its own. See `BuilderDraft.routineTargetKind`.
    kind: RoutineTargetKind?,
    /// The routine's percentage, as its two edges (null = none) — values, so the row skips every
    /// edit that is not its own.
    lo: Double?,
    hi: Double?,
    /// The routine's kilograms, the same way.
    loKg: Double?,
    hiKg: Double?,
    modifier: Modifier = Modifier,
    /// Which max the band is of — null is the peak. See `SetPlan.targetMaxSeconds`.
    basis: Int? = null,
    /// Timed lengths to offer beside "Peak max" — empty hides the choice (`MaxBasisChips`).
    basisOptions: List<Int> = emptyList(),
    onBasisChange: (Int?) -> Unit = {},
    /// Some grip in the routine has a critical force on file. Without one a percentage is of
    /// the max.
    hasCriticalForce: Boolean = false,
    onKindChange: (RoutineTargetKind) -> Unit = {},
    onKilogramsChange: (ClosedFloatingPointRange<Double>) -> Unit = {},
    /// The row grew: bring it up the page, or its choices open behind the Next button.
    onReveal: suspend () -> Unit = {},
    /// Writes the routine band and clears every set's own target: one band for all.
    onChange: (ClosedFloatingPointRange<Double>) -> Unit,
) {
    val palette = LocalGripPalette.current
    val reduceMotion = rememberReduceMotion()
    val kilograms = if (loKg != null && hiKg != null) loKg..hiKg else null
    // Kilograms outrank a percentage beside them, as in `PlanMath.targetBand`.
    val band = if (kilograms == null && lo != null && hi != null) lo..hi else null
    val ofCriticalForce = kind == RoutineTargetKind.PercentOfCriticalForce
    // DEBUG `--ez builderOpenTarget true` opens the editor for headless screenshots.
    val openForDebug = run.nuri.getagrip.BuildConfig.DEBUG &&
        androidx.activity.compose.LocalActivity.current?.intent?.getBooleanExtra("builderOpenTarget", false) == true
    var expanded by rememberSaveable { mutableStateOf(openForDebug) }
    /// Sticky once opened: a custom band landing on 20–30 % would otherwise close the steppers
    /// under the finger. A band no preset expresses is custom without being asked.
    var customChosen by rememberSaveable { mutableStateOf(false) }
    val custom = customChosen || (band != null && PRESETS.none { it.second == band })
    val showsBasis = band != null && !ofCriticalForce && basisOptions.isNotEmpty()
    /// How much of the editor is showing, to tell growing from shrinking.
    val openParts = when {
        !expanded -> 0
        kilograms != null -> 2
        band != null -> 3 + (if (custom) 1 else 0) + (if (showsBasis) 1 else 0)
        else -> 1
    }
    // Only what grows here, never a page that comes back with the row already open.
    val seenParts = remember { intArrayOf(openParts) }
    LaunchedEffect(openParts) {
        val grew = openParts > seenParts[0]
        seenParts[0] = openParts
        if (grew) onReveal()
    }
    // "100.0–150.0 kg" is twice as long as a percentage, so it takes a line of its own sooner.
    val stacked = LocalDensity.current.fontScale >= if (kilograms != null) 1.15f else 1.5f

    val valueText = when {
        kilograms != null -> WeightUnits.band(kilograms)
        band != null -> "${percent(band.start)}–${percent(band.endInclusive)} %"
        kind == null -> tr("Per set")
        else -> tr("None")
    }
    val interaction = remember { MutableInteractionSource() }
    val label = tr("Target load")
    val disclosure = tr(if (expanded) "Expanded" else "Collapsed")

    // No animateContentSize here: the disclosure below already animates its height, and the
    // two together animated every open and close twice (responsiveness audit, 2026-10-01).
    // The two conditional blocks inside get their own AnimatedVisibility instead.
    Column(modifier.testTag("routine.target").fillMaxWidth()) {
        val header: @Composable () -> Unit = {
            Text(
                valueText,
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
                color = if (band == null && kilograms == null) palette.inkTertiary else palette.inkPrimary,
            )
            Icon(
                if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = palette.inkTertiary,
                modifier = Modifier.padding(start = 6.dp).size(20.dp),
            )
        }
        val headerModifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(interactionSource = interaction, indication = null) { expanded = !expanded }
            .pressFeedback(interaction, scales = false)
            .semantics(mergeDescendants = true) {
                contentDescription = when {
                    band != null && ofCriticalForce -> "$label, ${L10n.tr("%s, of your critical force", valueText)}"
                    band != null && basis != null -> "$label, ${L10n.tr("%s, of your %d second max", valueText, basis)}"
                    else -> "$label, $valueText"
                }
                stateDescription = disclosure
                role = Role.Button
            }
        if (stacked) {
            Column(headerModifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = palette.inkPrimary)
                Row(verticalAlignment = Alignment.CenterVertically) { header() }
            }
        } else {
            Row(headerModifier, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        label,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = palette.inkPrimary,
                    )
                    if (band != null && ofCriticalForce) {
                        Text(tr("of your critical force"), style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary)
                    } else if (basis != null && band != null) {
                        Text(tr("of your %d s max", basis), style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary)
                    }
                }
                header()
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(Motion.state(reduceMotion)) + fadeIn(Motion.state(reduceMotion)),
            exit = shrinkVertically(Motion.state(reduceMotion)) + fadeOut(Motion.state(reduceMotion)),
        ) {
            Column(Modifier.padding(top = 6.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val kinds = RoutineTargetKind.entries.filter {
                    it != RoutineTargetKind.PercentOfCriticalForce || hasCriticalForce || ofCriticalForce
                }
                Column(Modifier.semantics { contentDescription = L10n.tr("Target load unit") }) {
                    ChipGrid(
                        // Three short words share a row; the critical force's long one gets its own.
                        base = 4,
                        lastFillsRow = true,
                        content = kinds.map { option ->
                            { m ->
                                Chip(option.title, kind == option, m.testTag("routine.target.${option.name}")
                                    .semantics { contentDescription = option.spoken }) {
                                    if (option == RoutineTargetKind.None || option == RoutineTargetKind.Weight) {
                                        customChosen = false
                                    }
                                    if (option != kind) onKindChange(option)
                                }
                            }
                        },
                    )
                }
                AnimatedVisibility(
                    visible = band != null,
                    enter = expandVertically(Motion.state(reduceMotion)) + fadeIn(Motion.state(reduceMotion)),
                    exit = shrinkVertically(Motion.state(reduceMotion)) + fadeOut(Motion.state(reduceMotion)),
                ) {
                    val cells = buildList<@Composable (Modifier) -> Unit> {
                        PRESETS.forEach { (title, range) ->
                            add { m ->
                                Chip("$title %", band == range && !custom, m) {
                                    customChosen = false
                                    onChange(range)
                                }
                            }
                        }
                        add { m -> Chip(tr("Custom"), custom, m) { customChosen = true } }
                    }
                    ChipGrid(base = 3, lastFillsRow = true, content = cells)
                }
                AnimatedVisibility(
                    visible = band != null && custom,
                    enter = expandVertically(Motion.state(reduceMotion)) + fadeIn(Motion.state(reduceMotion)),
                    exit = shrinkVertically(Motion.state(reduceMotion)) + fadeOut(Motion.state(reduceMotion)),
                ) { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val current = band ?: 0.20..0.30
                    IntValueRow(
                        title = tr("From"),
                        value = percent(current.start),
                        range = 1..100,
                        unit = "%",
                        control = ValueControl.Stepper,
                    ) { new -> customChosen = true; onChange(ordered(new / 100.0, current.endInclusive)) }
                    IntValueRow(
                        title = tr("To"),
                        value = percent(current.endInclusive),
                        range = 1..100,
                        unit = "%",
                        control = ValueControl.Stepper,
                    ) { new -> customChosen = true; onChange(ordered(current.start, new / 100.0)) }
                } }
                AnimatedVisibility(
                    visible = kilograms != null,
                    enter = expandVertically(Motion.state(reduceMotion)) + fadeIn(Motion.state(reduceMotion)),
                    exit = shrinkVertically(Motion.state(reduceMotion)) + fadeOut(Motion.state(reduceMotion)),
                ) {
                    // On their way out the numbers stay what they were.
                    val last = remember { arrayOf(kilograms) }
                    if (kilograms != null) last[0] = kilograms
                    last[0]?.let { WeightRows(it, onKilogramsChange) }
                }
                AnimatedVisibility(
                    visible = showsBasis,
                    enter = expandVertically(Motion.state(reduceMotion)) + fadeIn(Motion.state(reduceMotion)),
                    exit = shrinkVertically(Motion.state(reduceMotion)) + fadeOut(Motion.state(reduceMotion)),
                ) { MaxBasisChips(basis, basisOptions, onBasisChange) }
            }
        }
    }
}

/// From and To in the user's unit, half a kilogram or one pound a tap. They never cross: the
/// one pushed past the other takes it along.
@Composable
private fun WeightRows(band: ClosedFloatingPointRange<Double>, onChange: (ClosedFloatingPointRange<Double>) -> Unit) {
    val unit = WeightUnits.current
    val step = if (unit == WeightUnit.kg) 0.5 else 1.0
    // Up to the 250 kg a max can be typed to, in whole pounds for a pounds user.
    val range = step..floor(unit.fromKg(250.0))
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (isLower in listOf(true, false)) {
            ValueRow(
                title = if (isLower) tr("From") else tr("To"),
                value = unit.fromKg(if (isLower) band.start else band.endInclusive),
                range = range,
                unit = unit.symbol,
                step = step,
                decimals = 1,
                control = ValueControl.Stepper,
            ) { shown ->
                val kg = unit.toKg(shown)
                onChange(if (isLower) kg..maxOf(kg, band.endInclusive) else minOf(band.start, kg)..kg)
            }
        }
    }
}

private val RoutineTargetKind.title: String
    get() = when (this) {
        RoutineTargetKind.None -> L10n.tr("None")
        RoutineTargetKind.PercentOfMax -> L10n.tr("% of max")
        RoutineTargetKind.PercentOfCriticalForce -> L10n.tr("% of critical force")
        RoutineTargetKind.Weight -> WeightUnits.current.symbol
    }

private val RoutineTargetKind.spoken: String
    get() = if (this == RoutineTargetKind.Weight) WeightUnits.current.fullName else title

private fun percent(fraction: Double): Int = (fraction * 100).roundToIntSaturating()

private fun ordered(a: Double, b: Double): ClosedFloatingPointRange<Double> {
    val lo = a.coerceIn(0.01, 1.0)
    val hi = b.coerceIn(0.01, 1.0)
    return minOf(lo, hi)..maxOf(lo, hi)
}

/// The routine bands worth one tap. More is a menu again.
private val PRESETS: List<Pair<String, ClosedFloatingPointRange<Double>>> = listOf(
    "15–25" to 0.15..0.25,
    "20–30" to 0.20..0.30,
    "40–60" to 0.40..0.60,
    "80–100" to 0.80..1.00,
)
