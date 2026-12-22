// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.builder

import run.nuri.getagrip.ui.theme.armedText
import run.nuri.getagrip.ui.units.WeightUnits

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ceil
import run.nuri.getagrip.BuildConfig
import run.nuri.getagrip.engine.CriticalForceTable
import run.nuri.getagrip.engine.FingerSet
import run.nuri.getagrip.engine.GripPosition
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.HandMode
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.engine.MaxTable
import run.nuri.getagrip.engine.PlanMath
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.engine.TargetBasis
import run.nuri.getagrip.engine.roundToIntSaturating
import run.nuri.getagrip.ui.components.BandTrimmer
import run.nuri.getagrip.ui.components.Chip
import run.nuri.getagrip.ui.components.ChipGrid
import run.nuri.getagrip.ui.components.pressFeedback
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.theme.Motion
import run.nuri.getagrip.ui.theme.rememberReduceMotion

/// The target load for ONE set, as a single row on that set's editor.
///
/// A percentage only means kilograms once you know WHICH grip, so the row states the answer —
/// "20–30 % · 6.0–9.0 kg" — for the grip it sits on.
///
/// Stored as a PERCENTAGE by default: your max moves, and a routine prescribing last spring's
/// load is the bookkeeping this app refuses. Kilograms resolve fresh each session.
///
/// **Kilograms are typeable too** (Nuri, 2026-08-09): a percentage of an unmeasured max
/// resolves to no band at run time, found out mid-session. Custom defaults to kilograms
/// exactly when a percentage could not work.
///
/// **A percentage of CRITICAL FORCE too** (2026-10-31, `docs/TARGET_BASIS.md`): the unit is
/// chips — "% of max" · "% of critical force" · kilograms — shown under Custom, and beside a
/// preset once this grip has a critical force to be a percentage of. Neither reference ever
/// stands in for the other.
///
/// **SHUT BY DEFAULT — and its warning is not.** The editor measured ~293 pt, a third of an
/// expanded set row, on a screen where most sets carry no target.
@Composable
fun TargetBandRow(
    set: SetPlan,
    /// Every max on file, by grip and hand, so the row can show each hand's ACTUAL kilograms.
    maxes: MaxTable,
    /// Whether hands alternate. `bothHands` shares the edge, so there is no per-hand question and
    /// the row must not invent one.
    handMode: HandMode,
    modifier: Modifier = Modifier,
    /// Every critical force on file, by grip and hand — what a "% of critical force" band
    /// resolves against (`TargetBasis.criticalForce`).
    criticalForces: CriticalForceTable = CriticalForceTable(),
    /// The routine has a target, which a set without its own follows. "None" would then say the
    /// set runs without one.
    followsRoutine: Boolean = false,
    /// The routine's kilograms, where that is what it has: Custom starts from them.
    routineKilograms: ClosedFloatingPointRange<Double>? = null,
    onChange: (SetPlan) -> Unit,
) {
    val palette = LocalGripPalette.current

    /// CLOSED on every appearance — see the header note. DEBUG `--ez builderOpenTarget true`
    /// opens it for headless screenshots, which cannot tap.
    val openForDebug = BuildConfig.DEBUG &&
        androidx.activity.compose.LocalActivity.current?.intent?.getBooleanExtra("builderOpenTarget", false) == true
    var expanded by remember { mutableStateOf(openForDebug) }

    /// Sticky once opened: a custom band landing on 20–30 % would otherwise close the fields
    /// under the finger editing them.
    var showsCustomFields by remember { mutableStateOf(false) }

    val percentBand = set.targetPercentBand
    /// An explicit kilogram band OUTRANKS any percentage (`PlanMath.targetBand` order). Setting
    /// either clears the other, so the row never shows one and runs the other.
    val kgBand = set.targetBand
    val hasTarget = kgBand != null || percentBand != null
    /// The percentage is of CRITICAL FORCE, not of a max. See `TargetBasis`.
    val ofCriticalForce = set.targetBasis == TargetBasis.criticalForce
    /// Offered once this grip has been tested, or while the set already uses it, so a saved
    /// choice never vanishes.
    val offersCriticalForce = ofCriticalForce || criticalForces.hasAny(set.grip.key)
    /// Which max the percentage is of — null is the peak. See `SetPlan.targetMaxSeconds`.
    /// Never read for a percentage of critical force, which has no length.
    val basis = if (ofCriticalForce) null else set.targetMaxSeconds
    /// The unit the STORED band is in — the selection whenever a band exists.
    val storedUnit = when {
        kgBand != null -> Unit_.Kilograms
        ofCriticalForce -> Unit_.CriticalForce
        else -> Unit_.Percent
    }

    /// How a band is expressed. Not persisted: the STORED band and basis say which; this only
    /// holds the choice while no band exists yet.
    var unit by remember { mutableStateOf(storedUnit) }

    // Otherwise reopening a kilogram band would show percentage fields over it.
    LaunchedEffect(set.id) { unit = storedUnit }

    /// What the unit chips light: the stored band's unit, else the one being chosen.
    val currentUnit = if (hasTarget) storedUnit else unit
    /// Timed lengths worth a chip: what you have MEASURED on this grip, plus whatever is
    /// selected. Empty hides the row entirely — see `MaxBasisChips`.
    val basisOptions = (maxes.timedLengths(set.grip.key) + listOfNotNull(basis)).toSortedSet().toList()

    /// The hands this routine asks about, in the order the runner alternates them.
    val sides = if (handMode.sideCount > 1) listOf(Side.left, Side.right) else listOf(Side.both)

    /// The number this set's percentage resolves against for one hand — the max (peak or
    /// timed) or the critical force. Neither ever stands in for the other.
    fun reference(side: Side): Double? =
        if (ofCriticalForce) criticalForces.criticalForce(set.grip.key, side)
        else maxes.max(set.grip.key, side, basis)

    /// The kilograms this set asks of one hand, resolved locally because this row holds no
    /// `SessionPlan` for `PlanMath.targetBand`.
    fun resolved(side: Side): ClosedFloatingPointRange<Double>? {
        // An explicit band is already the answer, the same for both hands.
        if (kgBand != null) return kgBand
        val band = percentBand ?: return null
        val maxKg = reference(side) ?: return null
        if (maxKg <= 0) return null
        return PlanMath.roundedToHalfKg(maxKg * band.start)..
            PlanMath.roundedToHalfKg(maxKg * band.endInclusive)
    }

    val differsByHand = sides.size > 1 && resolved(Side.left) != resolved(Side.right)
    /// A percentage is set, and at least one hand has nothing to resolve it against.
    val unresolved = percentBand != null && sides.any { resolved(it) == null }
    val hasResolvableMax = sides.any { (reference(it) ?: 0.0) > 0 }

    fun applyPercent(lo: Double, hi: Double) {
        // `PlanMath.targetBand` ranks kg first, so a percentage beside kilograms would silently
        // lose; picking a percentage clears them.
        onChange(
            set.copy(
                targetLoPercent = lo, targetHiPercent = hi,
                targetLoKg = null, targetHiKg = null,
            ),
        )
    }

    fun applyKg(lo: Double, hi: Double) {
        onChange(
            set.copy(
                targetLoKg = lo, targetHiKg = hi,
                targetLoPercent = null, targetHiPercent = null, targetMaxSeconds = null,
                targetBasisRaw = null,
            ),
        )
    }

    fun clear() {
        onChange(
            set.copy(
                targetLoKg = null, targetHiKg = null,
                targetLoPercent = null, targetHiPercent = null, targetMaxSeconds = null,
                targetBasisRaw = null,
            ),
        )
        showsCustomFields = false
    }

    /// Picking a unit CONVERTS nothing it cannot: a percentage keeps its numbers when its
    /// basis changes (the kilograms on screen move, which is the point), and kilograms seed
    /// from what is on screen.
    fun selectUnit(new: Unit_) {
        if (new == currentUnit) return
        unit = new
        val lo = percentBand?.start ?: 0.20
        val hi = percentBand?.endInclusive ?: 0.30
        when (new) {
            Unit_.Kilograms -> {
                val seed = resolved(sides[0])
                applyKg(seed?.start ?: DEFAULT_KG_LO, seed?.endInclusive ?: DEFAULT_KG_HI)
            }
            Unit_.Percent -> onChange(
                set.copy(targetLoPercent = lo, targetHiPercent = hi, targetLoKg = null, targetHiKg = null)
                    .withTargetBasis(TargetBasis.max),
            )
            // A critical force has no length: a timed basis left behind would be noise.
            Unit_.CriticalForce -> onChange(
                set.copy(targetLoPercent = lo, targetHiPercent = hi, targetLoKg = null, targetHiKg = null,
                    targetMaxSeconds = null)
                    .withTargetBasis(TargetBasis.criticalForce),
            )
        }
    }

    fun matches(lo: Double, hi: Double): Boolean {
        // A kilogram band is never a percentage preset: 20 kg is not "20 %".
        if (kgBand != null) return false
        val band = percentBand ?: return false
        return abs(band.start - lo) < 0.001 && abs(band.endInclusive - hi) < 0.001
    }

    /// Custom mode: you asked for it, or no preset expresses the stored band (synced, or typed
    /// earlier). The second half stops a 17–22 % band opening as "None".
    val editingCustom = showsCustomFields || kgBand != null ||
        (percentBand != null && PRESETS.none { matches(it.lo, it.hi) })

    /// What a set without a target of its own runs with: the routine's, or none.
    val noTargetText = if (followsRoutine) tr("Routine") else tr("None")

    val valueText = when {
        kgBand != null -> WeightUnits.band(kgBand)
        percentBand == null -> noTargetText
        // **When the hands differ there is no single number to lead with**: show the percentage
        // (what you set, true of both hands); the caption carries the two loads.
        differsByHand -> percentText(percentBand)
        else -> resolved(sides[0])?.let { WeightUnits.band(it) } ?: percentText(percentBand)
    }

    // Only what the header cannot show: a hand with no max to resolve against, or the two
    // hands' different loads.
    val caption: String? = when {
        kgBand != null || percentBand == null -> null
        else -> {
            val resolvedSides = sides.filter { resolved(it) != null }
            when {
                // Named, not hinted: a percentage with no max resolves to no target at run time.
                // A timed basis never falls back to the peak, so it says which max is missing —
                // and a critical force basis never falls back to a max at all.
                resolvedSides.isEmpty() && ofCriticalForce ->
                    tr("No critical force for this grip yet. Test it in Benchmarks.")
                resolvedSides.isEmpty() && basis != null ->
                    tr("No %d s max for this grip yet. Measure one in Benchmarks.", basis)
                resolvedSides.isEmpty() ->
                    tr("No max for this grip yet. Measure one in Benchmarks.")
                resolvedSides.size < sides.size && ofCriticalForce -> {
                    val missing = sides.first { resolved(it) == null }
                    tr("No critical force for your %s hand yet. Test it in Benchmarks.",
                        missing.displayName.lowercase())
                }
                resolvedSides.size < sides.size && basis != null -> {
                    val missing = sides.first { resolved(it) == null }
                    tr("No %d s max for your %s hand yet. Measure one in Benchmarks.",
                        basis, missing.displayName.lowercase())
                }
                // One hand has a max, the other not (a left- or right-only max). Say WHICH, because the row
                // above shows a confident band for the other.
                resolvedSides.size < sides.size -> {
                    val missing = sides.first { resolved(it) == null }
                    tr(
                        "No max for your %s hand yet. Measure one in Benchmarks.",
                        missing.displayName.lowercase(),
                    )
                }
                !differsByHand -> null
                else -> {
                    val loads = sides.mapNotNull { side ->
                        resolved(side)?.let {
                            L10n.tr("%s %s", side.prompt.take(1), WeightUnits.band(it, withUnit = false))
                        }
                    }
                    if (ofCriticalForce) {
                        tr(
                            "%s of each hand's critical force · %s %s",
                            percentText(percentBand),
                            loads.joinToString(" · "),
                            WeightUnits.symbol,
                        )
                    } else {
                        WeightUnits.tr(
                            "%s of each hand's max · %s kg",
                            percentText(percentBand),
                            loads.joinToString(" · "),
                        )
                    }
                }
            }
        }
    }

    Column(
        modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // The row, always. Closed it is 44 dp and STATES THE LOAD; open it is the editor.
        val interactionSource = remember { MutableInteractionSource() }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = L10n.tr("Target load")
                    stateDescription = when {
                        percentBand == null || kgBand != null -> valueText
                        ofCriticalForce -> L10n.tr("%s, of your critical force", valueText)
                        basis != null -> L10n.tr("%s, of your %d second max", valueText, basis)
                        else -> valueText
                    }
                }
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                ) { expanded = !expanded }
                .pressFeedback(interactionSource, scales = false),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    tr("Target load"),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = palette.inkPrimary,
                )
                // Which max the percentage is OF, said even when shut: 90 % of a 10 s max and
                // 90 % of a peak are different sessions — and 80 % of critical force is about
                // half of 80 % of max.
                if (ofCriticalForce && percentBand != null && kgBand == null) {
                    Text(tr("of your critical force"), style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary)
                } else if (basis != null && percentBand != null && kgBand == null) {
                    Text(tr("of your %d s max", basis), style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary)
                }
            }
            Text(
                valueText,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                // Amber when a hand will go untargeted: the collapsed row's only way to say so.
                color = when {
                    unresolved -> palette.armedText
                    hasTarget -> palette.inkPrimary
                    else -> palette.inkTertiary
                },
                maxLines = 1,
            )
            Icon(
                if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = palette.inkTertiary,
                modifier = Modifier.size(20.dp),
            )
        }

        // **Collapsing a control must never collapse the reason it is broken**: an unresolvable
        // percentage stays explained with the editor shut.
        if (!expanded && unresolved && caption != null) {
            Text(
                caption,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = palette.armedText,
            )
        }

        // A disclosure uses `Motion.state` (flat under Reduce Motion), not Compose's unguarded
        // 400 ms default.
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(Motion.state(rememberReduceMotion())) +
                fadeIn(Motion.state(rememberReduceMotion())),
            exit = shrinkVertically(Motion.state(rememberReduceMotion())) +
                fadeOut(Motion.state(rememberReduceMotion())),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChipGrid(
                    base = 3,
                    content = buildList {
                        add { cell: Modifier ->
                            Chip(noTargetText, !hasTarget && !editingCustom, cell) { clear() }
                        }
                        PRESETS.forEach { preset ->
                            add { cell: Modifier ->
                                // Selected only while the custom fields are CLOSED: tapping Custom otherwise lit
                                // "20–30 %", the band it seeds from, beside two open fields.
                                Chip(
                                    tr("%s %%", preset.label),
                                    matches(preset.lo, preset.hi) && !editingCustom,
                                    cell,
                                ) {
                                    applyPercent(preset.lo, preset.hi)
                                    showsCustomFields = false
                                }
                            }
                        }
                        add { cell: Modifier ->
                            // For bands no chip holds — 17–22 % was Nuri's own example.
                            Chip(tr("Custom"), editingCustom, cell) {
                                showsCustomFields = true
                                if (hasTarget) {
                                    unit = storedUnit
                                } else if (routineKilograms != null) {
                                    unit = Unit_.Kilograms
                                    applyKg(routineKilograms.start, routineKilograms.endInclusive)
                                } else {
                                    // **Kilograms when a percentage could not work**: "20 % of your max" with no max
                                    // resolves to nothing at run time.
                                    unit = if (hasResolvableMax) Unit_.Percent else Unit_.Kilograms
                                    if (unit == Unit_.Kilograms) {
                                        applyKg(DEFAULT_KG_LO, DEFAULT_KG_HI)
                                    } else {
                                        applyPercent(0.20, 0.30)
                                    }
                                }
                            }
                        }
                    },
                )

                // WHICH UNIT: what the load is expressed in. Chips, because the choice is
                // categorical (a two-way segmented row inside Custom until critical force made it
                // three). Shown under Custom, where kilograms are a choice, and beside a preset once
                // critical force is one.
                if (editingCustom || (hasTarget && offersCriticalForce)) {
                    Column(
                        Modifier.semantics { contentDescription = L10n.tr("Target load unit") },
                    ) {
                        ChipGrid(
                            base = 3,
                            content = buildList {
                                Unit_.entries.forEach { option ->
                                    if (option != Unit_.CriticalForce || offersCriticalForce) add { cell: Modifier ->
                                        Chip(option.label, currentUnit == option,
                                            cell.testTag("target.unit.${option.name}")
                                                .semantics { contentDescription = option.spoken }) { selectUnit(option) }
                                    }
                                }
                            },
                        )
                    }
                }

                if (editingCustom) {
                    // ONE two-ended trimmer, replacing steppers that made "80 to 90" a dozen taps. Steps snap
                    // to the 5 % / 0.5 kg resolution targets round to.
                    if (currentUnit == Unit_.Kilograms) {
                        val lo = kgBand?.start ?: DEFAULT_KG_LO
                        val hi = kgBand?.endInclusive ?: DEFAULT_KG_HI
                        BandTrimmer(
                            lo = WeightUnits.fromKg(lo),
                            hi = WeightUnits.fromKg(hi),
                            scale = WeightUnits.sliderRange(0.0..kgScaleTop(kgBand?.endInclusive, sides, ::reference)),
                            step = 0.5,
                            format = { "${WeightUnits.formatDisplayed(it)} ${WeightUnits.symbol}" },
                            spokenUnit = WeightUnits.spoken,
                        ) { newLo, newHi -> applyKg(WeightUnits.toKg(newLo), WeightUnits.toKg(newHi)) }
                    } else {
                        BandTrimmer(
                            lo = percentBand?.start ?: 0.20,
                            hi = percentBand?.endInclusive ?: 0.30,
                            scale = SetPlan.percentRange,
                            step = 0.05,
                            format = { percentUnit(it) },
                            spokenUnit = if (ofCriticalForce) tr("percent of critical force") else tr("percent of max"),
                        ) { newLo, newHi -> applyPercent(newLo, newHi) }
                    }
                    val isPercent = currentUnit != Unit_.Kilograms
                    val currentLo = if (isPercent) percentBand?.start ?: 0.20 else kgBand?.start ?: DEFAULT_KG_LO
                    val currentHi = if (isPercent) percentBand?.endInclusive ?: 0.30 else kgBand?.endInclusive ?: DEFAULT_KG_HI
                    val factor = if (isPercent) 100.0 else WeightUnits.fromKg(1.0)
                    val bounds = if (isPercent) 1.0..100.0 else WeightUnits.fromKg(0.0..kgScaleTop(kgBand?.endInclusive, sides, ::reference))
                    for (lower in listOf(true, false)) {
                        run.nuri.getagrip.ui.components.ValueRow(
                            title = if (lower) tr("Lower bound") else tr("Upper bound"),
                            value = (if (lower) currentLo else currentHi) * factor,
                            range = bounds,
                            unit = if (isPercent) "%" else WeightUnits.symbol,
                            decimals = if (isPercent) 0 else 1,
                            control = run.nuri.getagrip.ui.components.ValueControl.None,
                        ) { typed ->
                            val value = if (isPercent) typed / 100.0 else WeightUnits.toKg(typed)
                            val lo = if (lower) value else minOf(value, currentLo)
                            val hi = if (lower) maxOf(value, currentHi) else value
                            if (isPercent) applyPercent(lo, hi) else applyKg(lo, hi)
                        }
                    }
                }

                // Only once this grip HAS a timed max (or the set already uses one): someone who
                // never measures one never meets the idea, and nobody can pick a max they lack.
                // Timed maxes refine "% of max" only — a critical force has no length.
                if (percentBand != null && kgBand == null && !ofCriticalForce && basisOptions.isNotEmpty()) {
                    MaxBasisChips(basis, basisOptions) { seconds -> onChange(set.copy(targetMaxSeconds = seconds)) }
                }

                if (caption != null) {
                    Text(
                        caption,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        // Amber only when a hand goes untargeted; a per-hand breakdown is not a warning.
                        color = if (unresolved) palette.armedText else palette.inkTertiary,
                    )
                }
            }
        }
    }
}

/// **Which max a percentage is OF** (2026-10-01): "Peak max" — every routine's meaning
/// before timed maxes, and the default — or a timed max, "90 % of your 10 s max". The
/// lengths are DERIVED (only what you have measured on the grip) and with none the row is
/// not drawn at all: the idea must not reach someone who never measures a timed max.
/// Twin of iOS `MaxBasisChips`.
@Composable
internal fun MaxBasisChips(selection: Int?, options: List<Int>, onSelect: (Int?) -> Unit) {
    val palette = LocalGripPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(tr("Percentage of your"), style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium, color = palette.inkSecondary)
        ChipGrid(base = 3, content = buildList {
            add { m -> Chip(tr("Peak max"), isSelected = selection == null, modifier = m.testTag("target.basis.peak")) { onSelect(null) } }
            options.forEach { seconds ->
                add { m ->
                    Chip(tr("%d s max", seconds), isSelected = selection == seconds,
                        modifier = m.testTag("target.basis.$seconds")) { onSelect(seconds) }
                }
            }
        })
    }
}

/// How a band is expressed — a percentage of the max, a percentage of CRITICAL FORCE
/// (2026-10-31), or kilograms. Trailing underscore because `Unit` is Kotlin's void type.
/// The label is a `get()` — see `Tab`.
private enum class Unit_(private val key: String) {
    Percent("% of max"),
    CriticalForce("% of critical force"),
    Kilograms("Kilograms");

    val label: String get() = if (this == Kilograms) WeightUnits.current.symbol else L10n.tr(key)
    val spoken: String get() = if (this == Kilograms) WeightUnits.current.fullName else label
}

private data class Preset(val label: String, val lo: Double, val hi: Double)

/// The one-tap bands. Low-intensity volume, the app's centre of gravity, gets two of four;
/// the others reach strength-endurance and max work.
private val PRESETS = listOf(
    Preset("15–25", 0.15, 0.25),
    Preset("20–30", 0.20, 0.30),
    Preset("40–60", 0.40, 0.60),
    Preset("80–100", 0.80, 1.00),
)

/// A kilogram band's start with nothing to seed it: the low-intensity no-hang load the app
/// is built around.
private const val DEFAULT_KG_LO = 10.0
private const val DEFAULT_KG_HI = 15.0

/// The kilogram scale's top: grows with the band and the strongest reference on file (max or
/// critical force), so a 10–15 kg band is not a sliver.
private fun kgScaleTop(
    bandTop: Double?,
    sides: List<Side>,
    reference: (Side) -> Double?,
): Double {
    val top = bandTop ?: DEFAULT_KG_HI
    val maxTop = sides.mapNotNull { reference(it) }.maxOrNull() ?: 0.0
    return ceil(maxOf(40.0, top * 1.3, maxTop * 1.2) / 5.0) * 5.0
}

private fun percentText(band: ClosedFloatingPointRange<Double>): String =
    L10n.tr("%d–%d %%", (band.start * 100).roundToIntSaturating(), (band.endInclusive * 100).roundToIntSaturating())

private fun percentUnit(fraction: Double): String =
    L10n.tr("%d %%", (fraction * 100).roundToIntSaturating())

/// One kilogram figure, to one decimal. LOCALE-SENSITIVE like every number a person reads;
/// the locale-free `Fmt.fixed` is for keys and exports.
internal fun kgText(kg: Double): String = WeightUnits.number(kg)

@Preview(name = "TargetBandRow", showBackground = true, widthDp = 360)
@Composable
private fun TargetBandRowPreview() {
    GetAGripTheme {
        val maxes = remember {
            MaxTable().apply {
                record(30.0, GripSpec(20, FingerSet.four, GripPosition.halfCrimp).key, Side.left)
                record(27.0, GripSpec(20, FingerSet.four, GripPosition.halfCrimp).key, Side.right)
            }
        }
        var set by remember {
            mutableStateOf(
                SetPlan(
                    grip = GripSpec(20, FingerSet.four, GripPosition.halfCrimp),
                    targetLoPercent = 0.20,
                    targetHiPercent = 0.30,
                ),
            )
        }
        Column(Modifier.padding(16.dp)) {
            TargetBandRow(set, maxes, HandMode.alternateEachRep) { set = it }
        }
    }
}
