// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.builder

import androidx.compose.runtime.saveable.Saver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import run.nuri.getagrip.engine.BlobCodec
import run.nuri.getagrip.engine.PlanMath
import run.nuri.getagrip.engine.RoutineDraft
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.engine.TargetBasis
import run.nuri.getagrip.ui.units.WeightUnit
import run.nuri.getagrip.ui.units.WeightUnits

/// The whole routine has a target, which a set without its own follows.
internal val SessionPlan.hasRoutineTarget: Boolean get() = targetBand != null || targetPercentBand != null

/// The builder's non-drawing decisions, lifted out so each is JVM-testable. Each rule was paid
/// for once on iOS and is easy to break: a stash outliving a Cancel returns as a ghost; a
/// disabled Save with its reason a screen away is a dead control.
object BuilderDraft {

    /// Materialize legacy inherited loads only in the local editor draft. No persistence
    /// occurs until Save, and explicit set targets keep their existing precedence.
    fun editable(draft: RoutineDraft): RoutineDraft {
        val kilograms = draft.plan.targetBand
        val band = draft.plan.targetPercentBand
        if (kilograms == null && band == null) return draft
        return draft.copy(plan = draft.plan.copy(
            sets = draft.plan.sets.map { set ->
                when {
                    set.hasTarget || set.hasPercentTarget -> set
                    // Kilograms first, as in `PlanMath.targetBand`.
                    kilograms != null -> set.copy(targetLoKg = kilograms.start, targetHiKg = kilograms.endInclusive)
                    // The basis travels with the band, or "80 % of critical force" would land on
                    // the set as 80 % of max.
                    else -> set.copy(
                        targetLoPercent = band?.start, targetHiPercent = band?.endInclusive,
                        targetMaxSeconds = draft.plan.targetMaxSeconds,
                        targetBasisRaw = draft.plan.targetBasisRaw)
                }
            },
            targetLoKg = null, targetHiKg = null,
            targetLoPercent = null, targetHiPercent = null, targetMaxSeconds = null, targetBasisRaw = null,
        ))
    }

    /// **The Rhythm page edits ONE routine-wide target.** `editable` spreads a routine band
    /// onto the sets; when every set carries the same kilograms and no percentage, or the same
    /// percentage and no kilograms, fold it back up so page 1 shows it. Resolution-preserving,
    /// and `RoutineDraft.normalized` demotes it again on Save.
    fun promotingUniformBand(draft: RoutineDraft): RoutineDraft {
        val sets = draft.plan.sets
        if (draft.plan.hasRoutineTarget) return draft
        val first = sets.firstOrNull() ?: return draft
        val kilograms = first.targetBand
        if (kilograms != null) {
            if (!sets.all { it.targetBand == kilograms && !it.hasPercentTarget }) return draft
            return withRoutineKilograms(draft, kilograms)
        }
        val band = first.targetPercentBand ?: return draft
        // The basis is part of the band: two sets at 90 % of different maxes do not share one,
        // and neither do 80 % of max and 80 % of critical force. Compared as the RESOLVED
        // basis, so a never-chosen raw (null) and an explicit "max" agree.
        if (!sets.all {
                !it.hasTarget && it.targetPercentBand == band &&
                    it.targetMaxSeconds == first.targetMaxSeconds && it.targetBasis == first.targetBasis
            }) {
            return draft
        }
        return draft.copy(plan = draft.plan.copy(
            targetLoPercent = band.start,
            targetHiPercent = band.endInclusive,
            targetMaxSeconds = first.targetMaxSeconds,
            targetBasisRaw = first.targetBasisRaw,
            sets = sets.map {
                it.copy(targetLoPercent = null, targetHiPercent = null, targetMaxSeconds = null, targetBasisRaw = null)
            },
        ))
    }

    /// What the builder opens on: legacy inheritance materialized, then a band every set
    /// shares folded up to the Rhythm page.
    fun opening(draft: RoutineDraft): RoutineDraft = promotingUniformBand(editable(draft))

    /// The Rhythm page's band, written — null is None.
    fun withRoutineBand(draft: RoutineDraft, band: ClosedFloatingPointRange<Double>?): RoutineDraft =
        draft.copy(plan = draft.plan.copy(
            targetLoKg = null,
            targetHiKg = null,
            targetLoPercent = band?.start,
            targetHiPercent = band?.endInclusive,
            targetMaxSeconds = if (band == null) null else draft.plan.targetMaxSeconds,
            targetBasisRaw = if (band == null) null else draft.plan.targetBasisRaw,
            sets = setsUnder(draft.plan, cleared = band == null),
        ))

    /// The same in kilograms: one typed load, which has no length and no basis.
    fun withRoutineKilograms(draft: RoutineDraft, band: ClosedFloatingPointRange<Double>): RoutineDraft =
        draft.copy(plan = draft.plan.copy(
            targetLoKg = band.start,
            targetHiKg = band.endInclusive,
            targetLoPercent = null,
            targetHiPercent = null,
            targetMaxSeconds = null,
            targetBasisRaw = null,
            sets = setsUnder(draft.plan),
        ))

    /// The sets' own targets give way when the routine first takes one, or none at all.
    /// Changing the routine's later leaves them: a set's own target outranks it.
    private fun setsUnder(plan: SessionPlan, cleared: Boolean = false): List<SetPlan> =
        if (cleared || !plan.hasRoutineTarget) plan.sets.map(::withoutTarget) else plan.sets

    private fun withoutTarget(set: SetPlan): SetPlan = set.copy(targetLoPercent = null, targetHiPercent = null,
        targetLoKg = null, targetHiKg = null, targetMaxSeconds = null, targetBasisRaw = null)

    /// What the Rhythm page's target is expressed in. null = the routine has none but some set
    /// carries its own, so "None" is not the whole story.
    fun routineTargetKind(plan: SessionPlan): RoutineTargetKind? = when {
        plan.targetBand != null -> RoutineTargetKind.Weight
        plan.targetPercentBand != null ->
            if (plan.targetBasis == TargetBasis.criticalForce) RoutineTargetKind.PercentOfCriticalForce
            else RoutineTargetKind.PercentOfMax
        plan.sets.any { it.hasTarget || it.hasPercentTarget } -> null
        else -> RoutineTargetKind.None
    }

    /// The other kind of target, chosen. From one percentage to the other the numbers stay (the
    /// kilograms move, which is the point); anything else starts at the low-intensity load the
    /// app is built around. The kind already chosen changes nothing.
    fun withRoutineTargetKind(draft: RoutineDraft, kind: RoutineTargetKind): RoutineDraft {
        val current = routineTargetKind(draft.plan)
        if (kind == current) return draft
        fun percentage(): RoutineDraft =
            if (current == RoutineTargetKind.PercentOfMax || current == RoutineTargetKind.PercentOfCriticalForce) draft
            else withRoutineBand(draft, 0.20..0.30)
        return when (kind) {
            RoutineTargetKind.None -> withRoutineBand(draft, null)
            RoutineTargetKind.PercentOfMax -> withRoutineTargetBasis(percentage(), TargetBasis.max)
            RoutineTargetKind.PercentOfCriticalForce -> withRoutineTargetBasis(percentage(), TargetBasis.criticalForce)
            RoutineTargetKind.Weight -> withRoutineKilograms(draft,
                if (WeightUnits.current == WeightUnit.kg) 10.0..15.0 else WeightUnits.toKg(25.0)..WeightUnits.toKg(35.0))
        }
    }

    /// Which max the Rhythm page's band is of — null is the peak.
    fun withRoutineBasis(draft: RoutineDraft, seconds: Int?): RoutineDraft =
        draft.copy(plan = draft.plan.copy(targetMaxSeconds = seconds))

    /// What the Rhythm page's band is a percentage OF — the max or critical force. A
    /// critical force has no length, so choosing it clears any timed basis.
    fun withRoutineTargetBasis(draft: RoutineDraft, basis: TargetBasis): RoutineDraft =
        draft.copy(plan = draft.plan.withTargetBasis(basis).let {
            if (basis == TargetBasis.criticalForce) it.copy(targetMaxSeconds = null) else it
        })

    /// **Custom timing** on one set. ON seeds both overrides with the routine's current values,
    /// so the steppers start where the set already was; OFF returns it to the routine.
    fun withCustomTiming(set: SetPlan, plan: SessionPlan, on: Boolean): SetPlan =
        if (on) set.copy(holdSeconds = PlanMath.hold(set, plan), restSeconds = PlanMath.rest(set, plan))
        else set.copy(holdSeconds = null, restSeconds = null)

    /// **The rescue copy COALESCES; it does not cancel-and-restart.** Restarting allocated a task
    /// per slider frame, each with a 500 ms sleep discarded a frame later. One pending write
    /// reading the LATEST draft gives the same result.
    const val stashDebounceMillis: Long = 500

    /// How long a removed set can be put back — the house 10 s window, shared with the store's undo,
    /// in place of a confirmation dialog.
    const val undoWindowMillis: Long = 10_000

    /// **The rescue copy is CREATE-ONLY**: restoring a stale draft into an edit could overwrite an
    /// unseen merge.
    fun stashes(mode: BuilderMode): Boolean = mode.isCreating

    /// Cancel IS undo, so it asks only whether there is anything to lose.
    fun isDirty(draft: RoutineDraft, seed: RoutineDraft): Boolean = draft != seed

    /// Save refuses exactly when the draft says why.
    fun canSave(draft: RoutineDraft): Boolean = draft.validationIssue == null

    /// **The live totals — or the validation reason the moment Save would refuse**, quoted under the
    /// title so a disabled Save's explanation sits right beside it.
    ///
    /// Creating, on the Rhythm page, with nothing built yet: no line rather than a complaint
    /// about sets the person has not reached.
    fun subtitle(draft: RoutineDraft, creating: Boolean = false, page: BuilderPage = BuilderPage.Sets): String {
        if (creating && page == BuilderPage.Rhythm && draft.plan.executable.sets.isEmpty()) return ""
        return draft.validationIssue ?: PlanMath.subtitleLine(draft.plan)
    }

    /// An hour of no-hangs is a CHOICE, not an error — this flags and never blocks.
    fun isVeryLong(draft: RoutineDraft): Boolean = PlanMath.totalSeconds(draft.plan) > 3600

    /// Whether the SETS disagree about their percentage band — see `overrideText`.
    fun percentBandsVary(draft: RoutineDraft): Boolean =
        draft.plan.executable.sets.map { it.targetPercentBand }.toSet().size > 1
}

/// The first of the two questions the Rhythm page's target asks: what it is expressed in.
enum class RoutineTargetKind { None, PercentOfMax, Weight, PercentOfCriticalForce }

/// **A draft across a configuration change** (the builder; Today's import preview has its own
/// `OptionalImportRequestSaver` over the same JSON), using the rescue stash's own JSON, so one
/// serialization must stay lossless. A draft that will not encode saves nothing and the screen
/// reopens on its seed.
val RoutineDraftSaver: Saver<RoutineDraft, String> = Saver(
    save = { BlobCodec.encode(it) },
    restore = { text -> BlobCodec.decode(text) { RoutineDraft.fromJson(it) } },
)

/** One pending rescue write reads the latest draft even during a continuous drag. */
internal class DraftStashCoalescer(
    private val scope: CoroutineScope,
    private val stashLatest: () -> Unit,
) {
    private var pending: Job? = null

    fun changed() {
        if (pending?.isActive == true) return
        pending = scope.launch {
            delay(BuilderDraft.stashDebounceMillis)
            stashLatest()
        }
    }
}
