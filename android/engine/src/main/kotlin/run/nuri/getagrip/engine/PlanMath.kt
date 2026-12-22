// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.engine

import java.text.NumberFormat
import java.util.Locale

/// One executable rep, fully resolved. EVERYTHING the app says about a routine — the
/// "≈21 min", the per-side totals, the row clocks, the order the runner executes — is
/// a fold over this ONE list. A parallel closed form would eventually disagree with the
/// runner, invisibly without a stopwatch.
data class RepSlot(
    /// Index into `plan.executable.sets` — NOT into the authored sets, so a zero-rep
    /// set can never shift what a logged rep points at.
    val setIndex: Int,

    /// 0-based within its set, counting BOTH sides.
    val repIndex: Int,
    val side: Side,
    val grip: GripSpec,
    val holdSeconds: Int,

    /// The set's lead-in, on rep 0 only; 0 otherwise.
    val leadInBefore: Int,

    /// The intra-set rest, the SET BREAK on a set's last rep, or 0 at the very end of
    /// the session — nobody rests after the last pull, and counting that rest would put
    /// a minute of nothing into every estimate.
    val restAfter: Int,
    val isFirstOfSet: Boolean,
    val isLastOfSet: Boolean,

    /// The load to aim for in kilograms, ALREADY RESOLVED per hand by `PlanMath.sequence`
    /// against the max and critical force tables frozen at session start, so nothing
    /// downstream looks up either. null when the set has no target or its grip has nothing
    /// on file to take the percentage of.
    val targetBand: ClosedFloatingPointRange<Double>? = null,
) {
    val id: String get() = "$setIndex.$repIndex"
    val totalSeconds: Int get() = leadInBefore + holdSeconds + restAfter
}

/// The routine's arithmetic and its frozen copy, as pure functions. No state, no
/// clock, no formatter that behaves differently in another locale.
object PlanMath {

    // MARK: - Inheritance resolution

    /// The ONLY readers of `SetPlan.holdSeconds`. Everything else asks for the resolved
    /// value, so "null means follow the routine" is expressed once.
    fun hold(set: SetPlan, plan: SessionPlan): Int = set.holdSeconds ?: plan.holdSeconds

    /// The ONLY readers of `SetPlan.restSeconds`.
    fun rest(set: SetPlan, plan: SessionPlan): Int = set.restSeconds ?: plan.restSeconds

    /// The ONE place a target load is decided, in strict precedence:
    ///
    /// 1. **kilograms typed on this set** — the most specific thing anyone can say, and
    ///    a number a person typed must never be second-guessed by arithmetic;
    /// 2. **this set's own percentage** of `maxKg`;
    /// 3. **the routine's kilograms**, for the sets with no target of their own;
    /// 4. **the routine's percentage** of `maxKg` — the inheritance that makes "all six
    ///    sets at 17–22 %" a single edit, exactly like `hold` and `rest`;
    /// 5. **nothing**.
    ///
    /// `maxKg` is the REFERENCE the percentage is of — a max or a critical force, per
    /// `targetBasis`; `referenceKg` picks it. A null collapses 2 and 4 to nothing rather
    /// than to a guess: there is no percentage of a number nobody has recorded, and
    /// inventing one would put a confident kilogram figure on a screen somebody trains against.
    fun targetBand(set: SetPlan, plan: SessionPlan, maxKg: Double?): ClosedFloatingPointRange<Double>? {
        targetKilograms(set, plan)?.let { return it }
        val percent = targetPercent(set, plan) ?: return null
        if (maxKg == null || maxKg <= 0) return null
        val lo = roundedToHalfKg(maxKg * percent.start)
        val hi = roundedToHalfKg(maxKg * percent.endInclusive)
        return minOf(lo, hi)..maxOf(lo, hi)
    }

    /// WHICH max a set's percentage is of: null is the peak, otherwise a timed max of that
    /// many seconds. It travels WITH the percentage — the set's own when the set has its
    /// own band, the routine's when it inherits.
    ///
    /// null too when the percentage is of CRITICAL FORCE: a CF has no length, and a stray
    /// length left beside it must never send a CF set looking up a timed max. Callers that
    /// print "peak" for null ask `targetBasis` first.
    fun maxSeconds(set: SetPlan, plan: SessionPlan): Int? {
        if (targetBasis(set, plan) != TargetBasis.max) return null
        return if (set.targetPercentBand != null) set.targetMaxSeconds else plan.targetMaxSeconds
    }

    /// WHAT a set's percentage is of — max or critical force. It travels with the
    /// percentage like `maxSeconds`: the set's own basis when the set has its own band,
    /// the routine's when it inherits, so a band and its basis never come from two levels.
    fun targetBasis(set: SetPlan, plan: SessionPlan): TargetBasis =
        if (set.targetPercentBand != null) set.targetBasis else plan.targetBasis

    /// The max a set's percentage resolves against for one hand — peak or timed. A timed
    /// basis with no timed max on file is null, NEVER the peak. Max basis only; callers
    /// resolving a target use `referenceKg`, which also knows critical force.
    fun maxKg(set: SetPlan, plan: SessionPlan, side: Side, maxes: MaxTable): Double? =
        maxes.max(set.grip.key, side, maxSeconds(set, plan))

    /// The number a set's percentage resolves against for one hand: the max (peak or
    /// timed, per `maxSeconds`) or the critical force, per `targetBasis`. Each table keeps
    /// its own rules and NEITHER falls back to the other: a missing CF is no target, never
    /// "the max will do" — 80 % of max is roughly twice 80 % of CF.
    fun referenceKg(
        set: SetPlan,
        plan: SessionPlan,
        side: Side,
        maxes: MaxTable,
        criticalForces: CriticalForceTable,
    ): Double? = when (targetBasis(set, plan)) {
        TargetBasis.max -> maxKg(set, plan, side, maxes)
        TargetBasis.criticalForce -> criticalForces.criticalForce(set.grip.key, side)
    }

    /// The percentage band a set will USE, ignoring a kg band of its own — what the builder
    /// shows as "following the routine". null when neither level sets one, or when what the
    /// routine sets is kilograms.
    fun targetPercent(set: SetPlan, plan: SessionPlan): ClosedFloatingPointRange<Double>? =
        set.targetPercentBand ?: if (plan.targetBand == null) plan.targetPercentBand else null

    /// The kilograms a set will USE: its own, or the routine's when it has no target of its
    /// own. The set's own percentage outranks the routine's kilograms.
    fun targetKilograms(set: SetPlan, plan: SessionPlan): ClosedFloatingPointRange<Double>? =
        set.targetBand ?: if (set.targetPercentBand == null) plan.targetBand else null

    /// The load for ONE rep, resolved against that rep's hand. A set covers both hands and
    /// they do not share a max, so this is computed per REP — see `sequence`. A kg band
    /// typed on the set or the routine stays hand-agnostic: splitting a typed 8 kg into
    /// 8.4 / 7.6 would second-guess a number a person typed. Per-hand loads come from percentages.
    fun targetBand(
        set: SetPlan,
        plan: SessionPlan,
        side: Side,
        maxes: MaxTable,
        criticalForces: CriticalForceTable = CriticalForceTable(),
    ): ClosedFloatingPointRange<Double>? =
        targetBand(set, plan, referenceKg(set, plan, side, maxes, criticalForces))

    /// Bake every percentage target down to today's kilograms, keyed by each set's grip.
    ///
    /// A retained set-level utility; no current screen depends on it. NOT the
    /// session-start path: the runner freezes a MaxTable and `sequence` resolves each
    /// hand, whereas one band baked onto a set would hand both hands the same kilograms.
    /// Sets without a max keep no band; percentages stay untouched.
    fun resolvingTargets(
        plan: SessionPlan,
        maxes: MaxTable,
        criticalForces: CriticalForceTable = CriticalForceTable(),
    ): SessionPlan = plan.copy(
        sets = plan.sets.map { set ->
            val band = targetBand(set, plan, Side.both, maxes, criticalForces) ?: return@map set
            set.copy(targetLoKg = band.start, targetHiKg = band.endInclusive)
        }
    )

    /// THE single ×2 resolver: `repsPerSide × mode.sideCount`. Nowhere else in the app
    /// may multiply by a side count — that is how a routine quietly becomes twice as
    /// long as its own summary claims.
    fun repCount(set: SetPlan, mode: HandMode): Int = maxOf(0, set.repsPerSide) * mode.sideCount

    // MARK: - Sides

    /// Which hand pulls rep `r` of a set. `setIndex` is deliberately NOT a parameter:
    /// alternation RESETS to the start side at every set boundary, so the answer depends
    /// only on the position WITHIN the set, and a setIndex argument would be dead weight
    /// that invites someone to "use" it and break the rule.
    ///
    ///   `alternateEachRep`, 3/side → L R L R L R (`alternateRounds` the same)
    ///   `alternateEachSet`, 3/side → L L L R R R
    ///   `bothHands`,        3/side → B B B
    ///
    /// `startingHand = right` mirrors the two alternating rows (R L R L R L, R R R L L L)
    /// and changes nothing under `bothHands`.
    fun side(forRep: Int, mode: HandMode, repsPerSide: Int, startingHand: Side = Side.left): Side {
        val rep = maxOf(0, forRep)
        val first = mode.startSide(startingHand)
        return when (mode) {
            HandMode.bothHands -> Side.both
            HandMode.alternateEachRep, HandMode.alternateRounds -> if (rep % 2 == 0) first else first.other
            HandMode.alternateEachSet -> if (rep < maxOf(0, repsPerSide)) first else first.other
        }
    }

    fun handSequence(set: SetPlan, plan: SessionPlan): List<Side> =
        (0 until repCount(set, plan.handMode)).map {
            side(
                forRep = it,
                mode = plan.handMode,
                repsPerSide = set.repsPerSide,
                startingHand = plan.startingHand,
            )
        }

    // MARK: - Rests

    /// The least time between two pulls under `alternateRounds` when there is no gauge: the
    /// next pull starts by itself, so the hands need a moment to swap, never longer than the
    /// rest. With a gauge a rested hand may pull as soon as the other has let go.
    const val handSwitchSeconds = 5

    /// The rest after one pull as the routine plans it. `rep` and `set` count the sets that
    /// run (`SessionPlan.executable`), like `RepSlot` and `RepSummary`.
    ///
    /// The last pull of a set is followed by the WHOLE set break, and the last pull of the
    /// session by nothing. `RepSlot.restAfter` is what is left of a break once the next
    /// set's lead-in is counted inside it (`breakRest`).
    fun gapAfter(rep: Int, set: Int, plan: SessionPlan, timerOnly: Boolean = false): Int {
        val live = plan.executable
        val slots = sequence(live, timerOnly = timerOnly)
        return gapAfter(slots.indexOfFirst { it.setIndex == set && it.repIndex == rep }, slots, live)
    }

    fun gapAfter(slot: Int, slots: List<RepSlot>, plan: SessionPlan): Int {
        if (slot < 0 || slot + 1 >= slots.size) return 0
        // The break as the routine states it, also where a lead-in is longer than it. Under
        // `alternateRounds` it can be longer: the hand that starts the next set may still rest.
        if (slots[slot].isLastOfSet && plan.handMode != HandMode.alternateRounds) return plan.setBreakSeconds
        return slots[slot].restAfter + slots[slot + 1].leadInBefore
    }

    /// The rest between two pulls of one set. Under `alternateRounds` the typed rest belongs
    /// to a HAND and runs through the other hand's pull. The second hand comes in rested, so
    /// it follows at once; the first is then owed what its rest has left. A plan can only
    /// assume every pull takes exactly its hold: the runner goes by when each hand let go.
    private fun restWithin(set: SetPlan, afterRep: Int, plan: SessionPlan, timerOnly: Boolean): Int {
        val full = rest(set, plan)
        if (plan.handMode != HandMode.alternateRounds) return full
        val swap = if (timerOnly) minOf(handSwitchSeconds, full) else 0
        return if (afterRep % 2 == 0) swap else maxOf(swap, full - swap - hold(set, plan))
    }

    // MARK: - The sequence

    /// The whole session, rep by rep. Zero-rep sets are dropped ENTIRELY (no lead-in, no
    /// set break): an emptied row is not a pause.
    ///
    /// `maxes` and `criticalForces` make loads per-hand, since only a rep knows its hand.
    /// Callers that want the session's shape rather than its loads (totals, estimates) pass
    /// the empty defaults — and an empty CF table resolves every CF-based set to no target.
    fun sequence(
        plan: SessionPlan,
        maxes: MaxTable = MaxTable(),
        criticalForces: CriticalForceTable = CriticalForceTable(),
        timerOnly: Boolean = false,
    ): List<RepSlot> {
        val live = plan.executable
        val slots = mutableListOf<RepSlot>()
        for ((setIndex, set) in live.sets.withIndex()) {
            val reps = repCount(set, live.handMode)
            if (reps <= 0) continue
            val holdSeconds = hold(set, live)
            val isLastSet = setIndex == live.sets.size - 1
            for (repIndex in 0 until reps) {
                val isFirst = repIndex == 0
                val isLast = repIndex == reps - 1
                val repSide = side(
                    forRep = repIndex,
                    mode = live.handMode,
                    repsPerSide = set.repsPerSide,
                    startingHand = live.startingHand,
                )
                slots.add(
                    RepSlot(
                        setIndex = setIndex,
                        repIndex = repIndex,
                        side = repSide,
                        grip = set.grip,
                        holdSeconds = holdSeconds,
                        leadInBefore = if (isFirst) live.leadInSeconds else 0,
                        // A band already BAKED onto the set wins: it is either a number the
                        // user typed or one `resolvingTargets` froze, and both outrank a
                        // fresh lookup. Otherwise resolve for THIS hand.
                        targetBand = set.targetBand
                            ?: targetBand(set, live, repSide, maxes, criticalForces),
                        restAfter = if (isLast) (if (isLastSet) 0 else breakRest(live))
                        else restWithin(set, afterRep = repIndex, plan = live, timerOnly = timerOnly),
                        isFirstOfSet = isFirst,
                        isLastOfSet = isLast,
                    )
                )
            }
        }
        if (live.handMode == HandMode.alternateRounds) planHandRests(slots, live, timerOnly)
        return slots
    }

    /// Each hand's rest walked through the whole session, across the set breaks too, by the rule
    /// the runner goes by: a hand is owed what its own rest has left.
    private fun planHandRests(slots: MutableList<RepSlot>, plan: SessionPlan, timerOnly: Boolean) {
        var now = 0
        var leftRested = 0
        var rightRested = 0
        for (index in 0 until slots.size - 1) {
            val slot = slots[index]
            val next = slots[index + 1]
            val full = rest(plan.sets[slot.setIndex], plan)
            now += slot.leadInBefore + slot.holdSeconds
            if (slot.side == Side.left) leftRested = now + full else rightRested = now + full
            var gap = maxOf((if (next.side == Side.left) leftRested else rightRested) - now,
                if (timerOnly) minOf(handSwitchSeconds, full) else 0)
            if (slot.isLastOfSet) gap = maxOf(gap, plan.setBreakSeconds) - next.leadInBefore
            slots[index] = slot.copy(restAfter = maxOf(0, gap))
            now += slots[index].restAfter
        }
    }

    // MARK: - Totals

    /// The rest between two sets. The next set's lead-in counts down inside the break, so
    /// a 180 s break with a 5 s lead-in rests 175 s and then counts down 5. A lead-in longer
    /// than the break runs in full.
    fun breakRest(plan: SessionPlan): Int = maxOf(0, plan.setBreakSeconds - plan.leadInSeconds)

    /// One set, EXCLUDING its trailing break: `leadIn + reps·hold + the rests between them`.
    /// The break belongs to the gap between two sets, not to either of them, which is
    /// what makes the last set's row clock honest.
    fun setSeconds(set: SetPlan, plan: SessionPlan, timerOnly: Boolean = false): Int {
        val reps = repCount(set, plan.handMode)
        if (reps <= 0) return 0
        return plan.leadInSeconds + reps * hold(set, plan) +
            (0 until reps - 1).sumOf { restWithin(set, afterRep = it, plan = plan, timerOnly = timerOnly) }
    }

    /// Fold the same resolved set timing used by `sequence`, without allocating every
    /// pull just to show a builder total. Zero-pull sets contribute no lead-in or break.
    fun totalSeconds(plan: SessionPlan, timerOnly: Boolean = false): Int {
        val live = plan.executable
        // A hand's rest runs on from one set into the next, so only the whole walk knows it.
        if (live.handMode == HandMode.alternateRounds) {
            return sequence(live, timerOnly = timerOnly).sumOf { it.totalSeconds }
        }
        return live.sets.sumOf { setSeconds(it, live, timerOnly) } + maxOf(0, live.sets.size - 1) * breakRest(live)
    }

    /// Time under tension across the whole session (both sides together).
    fun tensionSeconds(plan: SessionPlan): Int =
        plan.executable.sets.sumOf { repCount(it, plan.handMode) * hold(it, plan) }

    fun totalReps(plan: SessionPlan): Int = setReps(plan).sum()

    /// The same count, set by set. A recorded pull's `setIndex` is its place in here.
    fun setReps(plan: SessionPlan): List<Int> = plan.executable.sets.map { repCount(it, plan.handMode) }

    fun setCount(plan: SessionPlan): Int = plan.executable.sets.size

    /// null when `handMode.sideCount == 1` — the copy then drops "per side" rather than
    /// lying about a division that did not happen.
    fun repsPerSide(plan: SessionPlan): Int? {
        val sides = plan.handMode.sideCount
        if (sides <= 1) return null
        return totalReps(plan) / sides
    }

    fun tensionSecondsPerSide(plan: SessionPlan): Int? {
        val sides = plan.handMode.sideCount
        if (sides <= 1) return null
        return tensionSeconds(plan) / sides
    }

    fun tensionSecondsPerSide(set: SetPlan, plan: SessionPlan): Int? =
        tensionSecondsPerSide(set, plan.handMode, hold(set, plan))

    /// The same figure for a caller that has already resolved the hold — the grip card,
    /// which deliberately does not hold a whole `SessionPlan`. Delegated to by the
    /// variant above, so the two can never drift.
    fun tensionSecondsPerSide(set: SetPlan, mode: HandMode, resolvedHold: Int): Int? {
        if (mode.sideCount <= 1) return null
        return maxOf(0, set.repsPerSide) * resolvedHold
    }

    /// The edge, only when every set agrees on one. null → the meta line omits it rather
    /// than naming one of several. A custom exercise has no edge and no say in it.
    fun sharedEdgeMM(plan: SessionPlan): Int? {
        val edges = plan.executable.sets.filter { !it.grip.position.isExercise }.map { it.grip.edgeMM }
        val first = edges.firstOrNull() ?: return null
        return if (edges.all { it == first }) first else null
    }

    // MARK: - Per-grip totals

    data class GripTotals(
        val grip: GripSpec,
        /// Summed across every set using this grip, in reps PER SIDE.
        val repsPerSide: Int,
        val totalReps: Int,
        val tensionSeconds: Int,
    ) {
        /// Computed, never stored: a stored copy of derived copy is a second source of
        /// truth, and this one would be the string a user reads.
        val line: String
            get() {
                val sides = if (repsPerSide > 0) totalReps / repsPerSide else 1
                if (sides <= 1) {
                    val pullWord = if (totalReps == 1) L10n.tr("pull") else L10n.tr("pulls")
                    val pulls = L10n.tr("%d %s", totalReps, pullWord)
                    return L10n.tr("%s · %s under tension", pulls, clockText(tensionSeconds))
                }
                return L10n.tr(
                    "%d per side · %s under tension per side",
                    repsPerSide,
                    clockText(tensionSeconds / sides),
                )
            }
    }

    /// Merged by CANONICAL KEY, in first-appearance order. Order is first-appearance and
    /// not sorted because the routine's own order is the thing the user recognises.
    fun gripTotals(plan: SessionPlan): List<GripTotals> {
        val live = plan.executable
        val order = mutableListOf<String>()
        val merged = mutableMapOf<String, GripTotals>()
        for (set in live.sets) {
            val reps = repCount(set, live.handMode)
            if (reps <= 0) continue
            val key = set.grip.key
            val tension = reps * hold(set, live)
            val existing = merged[key]
            if (existing != null) {
                merged[key] = existing.copy(
                    repsPerSide = existing.repsPerSide + set.repsPerSide,
                    totalReps = existing.totalReps + reps,
                    tensionSeconds = existing.tensionSeconds + tension,
                )
            } else {
                order.add(key)
                merged[key] = GripTotals(
                    grip = set.grip,
                    repsPerSide = set.repsPerSide,
                    totalReps = reps,
                    tensionSeconds = tension,
                )
            }
        }
        return order.mapNotNull { merged[it] }
    }

    // MARK: - Load

    /// null when `maxKg <= 0`: there is no percentage of a max nobody has recorded, and
    /// a 0 % caption is worse than no caption.
    fun percentOfMax(kg: Double, maxKg: Double): Double? {
        if (maxKg <= 0) return null
        return kg / maxKg
    }

    /// The Emil-Abrahamsson low-intensity band by default: 20–30 % of max.
    fun suggestedBand(
        maxKg: Double,
        percent: ClosedFloatingPointRange<Double> = 0.20..0.30,
    ): ClosedFloatingPointRange<Double>? {
        if (maxKg <= 0) return null
        val lo = roundedToHalfKg(maxKg * percent.start)
        val hi = roundedToHalfKg(maxKg * percent.endInclusive)
        return minOf(lo, hi)..maxOf(lo, hi)
    }

    /// Half-kilo steps, because that is the resolution a person can actually hold — and
    /// because a target of 7.3 kg reads as a measurement rather than as a suggestion.
    ///
    /// TRANSLATION NOTE: Swift's `Double.rounded()` is half-away-from-zero. Neither
    /// `kotlin.math.round` (`Math.rint`, half to EVEN) nor `Math.round` (half UP, so
    /// −0.5 → 0) matches it, and both differ on exactly the tie a half-kilo grid
    /// manufactures, so the rule is written out.
    fun roundedToHalfKg(kg: Double): Double = roundedHalfAwayFromZero(kg * 2) / 2

    private fun roundedHalfAwayFromZero(v: Double): Double =
        if (v < 0) -Math.floor(-v + 0.5) else Math.floor(v + 0.5)

    // MARK: - Per-hand loads, as words

    /// What this set asks of each hand: `"5.5–8.0 kg"` when the hands agree, and
    /// `"L 5.5–8.0 · R 5.0–7.5 kg"` when they do not. THE one place per-hand load copy is
    /// decided, so the builder, wrap-up and runner cannot disagree.
    ///
    /// null when neither hand resolves — the caller then says "no max" rather than
    /// printing an empty band.
    fun targetText(
        set: SetPlan,
        plan: SessionPlan,
        maxes: MaxTable,
        criticalForces: CriticalForceTable = CriticalForceTable(),
    ): String? {
        // One side means the hands are on the edge together; there is no per-hand
        // question to answer and "L … · R …" would invent one.
        if (plan.handMode.sideCount <= 1) {
            return targetBand(set, plan, Side.both, maxes, criticalForces)?.let { bandText(it) }
        }
        val left = targetBand(set, plan, Side.left, maxes, criticalForces)
        val right = targetBand(set, plan, Side.right, maxes, criticalForces)
        return when {
            left == null && right == null -> null
            left != null && right != null && left == right -> bandText(left)
            left != null && right != null ->
                L10n.tr("L %s · R %s", bandText(left, withUnit = false), bandText(right))
            // Exactly one hand resolves (a one-handed max, no both-hands max). Name it: a bare
            // band would read as applying to both.
            left != null -> L10n.tr("L %s", bandText(left))
            else -> L10n.tr("R %s", bandText(right!!))
        }
    }

    /// True when this set will ask the two hands for different loads — what a caller
    /// checks before spending the width on two figures.
    fun targetDiffersByHand(
        set: SetPlan,
        plan: SessionPlan,
        maxes: MaxTable,
        criticalForces: CriticalForceTable = CriticalForceTable(),
    ): Boolean {
        if (plan.handMode.sideCount <= 1) return false
        return targetBand(set, plan, Side.left, maxes, criticalForces) !=
            targetBand(set, plan, Side.right, maxes, criticalForces)
    }

    /// Distinct grips in the plan that cannot resolve a target for at least ONE hand.
    /// Per hand, not per grip: a left-only max leaves the right hand with nothing, and a
    /// count that missed it would report a fully-loaded routine that is half unloaded.
    ///
    /// Basis-aware: a set at "% of critical force" counts a hand with no CF on file, never
    /// a hand with no max.
    fun untargetedGripCount(
        plan: SessionPlan,
        maxes: MaxTable,
        criticalForces: CriticalForceTable = CriticalForceTable(),
    ): Int {
        val live = plan.executable
        val seen = mutableSetOf<String>()
        var count = 0
        for (set in live.sets) {
            if (seen.contains(set.grip.key)) continue
            val sides = if (live.handMode.sideCount > 1) listOf(Side.left, Side.right) else listOf(Side.both)
            if (sides.any { targetBand(set, live, it, maxes, criticalForces) == null }) {
                seen.add(set.grip.key)
                count += 1
            }
        }
        return count
    }

    /// Missing benchmarks only; explicit kg targets and deliberately untargeted sets do not qualify.
    fun missingBenchmarkGripCount(
        plan: SessionPlan,
        maxes: MaxTable,
        criticalForces: CriticalForceTable = CriticalForceTable(),
    ): Int {
        val live = plan.executable
        return untargetedGripCount(live.copy(sets = live.sets.filter {
            it.targetBand == null && targetPercent(it, live) != null
        }), maxes, criticalForces)
    }

    /// One (grip, hand, basis) a percentage target needs and nothing on file answers — what
    /// the builder names ("No critical force for 20 mm · 3 fingers · Half crimp · left").
    data class MissingReference(
        val grip: GripSpec,
        val side: Side,
        val basis: TargetBasis,
        /// The timed-max length when `basis == max` and the max is timed; null otherwise.
        val maxSeconds: Int?,
    )

    /// Every hand a percentage set asks for and cannot resolve, in plan order, each
    /// (grip, hand, basis, length) once. Kilogram sets and untargeted sets never qualify.
    /// The hands are the ones the set's reps actually use (`handSequence`), in order.
    fun missingReferences(
        plan: SessionPlan,
        maxes: MaxTable,
        criticalForces: CriticalForceTable,
    ): List<MissingReference> {
        val live = plan.executable
        val seen = mutableSetOf<String>()
        val out = mutableListOf<MissingReference>()
        for (set in live.sets) {
            if (set.targetBand != null || targetPercent(set, live) == null) continue
            val basis = targetBasis(set, live)
            val seconds = maxSeconds(set, live)
            for (side in handSequence(set, live).distinct()) {
                if (referenceKg(set, live, side, maxes, criticalForces) != null) continue
                val identity = "${set.grip.key}|${side.rawValue}|${basis.rawValue}|${seconds ?: 0}"
                if (!seen.add(identity)) continue
                out.add(MissingReference(set.grip, side, basis, seconds))
            }
        }
        return out
    }

    /// TRANSLATION NOTE: Swift's `.formatted(.number.precision(.fractionLength(1)))` is
    /// LOCALE-SENSITIVE display text — a French phone reads "8,0–12,0 kg" — so its twin
    /// is `NumberFormat` on the DEFAULT locale, not `Fmt.fixed` (which is the locale-free
    /// wire formatter and belongs to keys and exports). Tests that assert these strings
    /// must pin `Locale.US`.
    fun bandText(band: ClosedFloatingPointRange<Double>, withUnit: Boolean = true): String {
        val formatter = NumberFormat.getNumberInstance(Locale.getDefault()).apply {
            minimumFractionDigits = 1
            maximumFractionDigits = 1
        }
        val lo = formatter.format(band.start)
        val hi = formatter.format(band.endInclusive)
        return if (withUnit) L10n.tr("%s–%s kg", lo, hi) else "$lo–$hi"
    }

    // MARK: - Peak intensity

    /// How hard a routine PRESCRIBES, as four bands a card colours itself from (Nuri,
    /// 2026-08-17). The UI owns the colours; this decides only WHICH band, so the
    /// boundaries are pinned by a test. **0.30 is `light` and 0.80 is `nearMax`** —
    /// calling a max effort moderate is the harmful direction to be wrong in.
    enum class IntensityBand {
        /// No set prescribes a load anything can resolve — NOT "easy". See
        /// `peakIntensity` for what makes a set contribute.
        unknown,

        /// ≤ 30 % of max: the Emil-Abrahamsson end of the range this app was built around.
        light,

        /// Between 30 % and 80 %, exclusive at both ends.
        moderate,

        /// ≥ 80 %, INCLUDING above 100 %: a percentage measured against a stale max is
        /// still a max effort, and clamping it would hide the one case worth seeing.
        nearMax;

        companion object {
            /// null → `unknown`, which is the whole reason the fraction is nullable: a
            /// routine that prescribes no load is not a light routine.
            fun band(fraction: Double?): IntensityBand {
                // Named, because a NaN fails both comparisons below and would otherwise be
                // reported as `moderate` — a confident answer about nothing.
                if (fraction == null || !fraction.isFinite()) return unknown
                if (fraction <= 0.30) return light
                if (fraction >= 0.80) return nearMax
                return moderate
            }
        }
    }

    /// The hardest load this routine prescribes, as a fraction of max (`0.85` is 85 %) —
    /// the difference between the daily 20 % no-hangs and a max day, in one number.
    ///
    /// Per set, in `targetBand`'s OWN precedence, so it cannot disagree with the loads
    /// the runner prescribes:
    /// - **A kg band** is divided by the max of each hand the set's reps use
    ///   (`handSequence`, with `MaxTable`'s fallbacks; a `both` rep never uses a
    ///   synthesised sum). The HIGHEST fraction wins: the weaker hand names the day.
    /// - **A percentage band** IS the intensity and needs no max.
    /// - **A percentage of CRITICAL FORCE** is restated against the PEAK max of each hand
    ///   (`percent × CF / peak`) and contributes only where BOTH are on file. Otherwise it
    ///   contributes nothing, so a CF routine with no tests reads `unknown` — the bleu rung,
    ///   as before — rather than its raw percentage: "80 %" of CF is a moderate load, and
    ///   colouring it as 80 % of max would cry wolf in red.
    ///
    /// A set that cannot resolve contributes NOTHING rather than blanking the answer;
    /// null only when no set contributed (a routine trained by feel). The HI bound is the
    /// intensity; a lone endpoint normalizes to `lo..lo`. Nothing is clamped to 1.0: a
    /// 110 % prescription against a stale max belongs in `nearMax`, not hidden at 100 %.
    fun peakIntensity(
        plan: SessionPlan,
        maxes: MaxTable,
        criticalForces: CriticalForceTable = CriticalForceTable(),
    ): Double? {
        var peak: Double? = null
        // Only a finite fraction may raise the peak: a NaN wins no comparison, so an
        // unguarded max would keep it and poison the whole answer.
        fun consider(fraction: Double) {
            if (!fraction.isFinite()) return
            val current = peak
            peak = if (current == null) fraction else maxOf(current, fraction)
        }
        // `executable`, like every other fold in this file: a zero-rep set is a row the
        // user has emptied out, and a band left on it prescribes nothing.
        val live = plan.executable
        for (set in live.sets) {
            val kg = targetKilograms(set, live)
            if (kg != null) {
                for (side in handSequence(set, live).toSet()) {
                    val maxKg = maxes.max(set.grip.key, side) ?: continue
                    if (maxKg <= 0) continue
                    consider(kg.endInclusive / maxKg)
                }
            } else {
                // A kg set never falls back to a percentage it also carries: a typed
                // number is never second-guessed by arithmetic.
                val percent = targetPercent(set, live) ?: continue
                val seconds = maxSeconds(set, live)
                if (targetBasis(set, live) == TargetBasis.criticalForce) {
                    for (side in handSequence(set, live).toSet()) {
                        val cf = criticalForces.criticalForce(set.grip.key, side) ?: continue
                        val peakKg = maxes.max(set.grip.key, side) ?: continue
                        if (peakKg <= 0) continue
                        consider(percent.endInclusive * cf / peakKg)
                    }
                } else if (seconds == null) {
                    consider(percent.endInclusive)
                } else {
                    // 90 % of a 10 s max is NOT 90 % of a peak — restate it against the peak
                    // where both are on file; with no peak, the set contributes nothing.
                    for (side in handSequence(set, live).toSet()) {
                        val timed = maxes.max(set.grip.key, side, seconds) ?: continue
                        val peakKg = maxes.max(set.grip.key, side) ?: continue
                        if (peakKg <= 0) continue
                        consider(percent.endInclusive * timed / peakKg)
                    }
                }
            }
        }
        return peak
    }

    // MARK: - Formatting

    /// "45 s" · "21 min 30 s" · "19 min". Hand-built rather than a platform components
    /// formatter, which spells numbers out in some locales and drops the seconds
    /// component in others.
    fun durationText(seconds: Int): String {
        val s = maxOf(0, seconds)
        if (s < 60) return DisplayText.token(L10n.tr("%d s", s))
        val minutes = s / 60
        val remainder = s % 60
        return DisplayText.token(
            if (remainder == 0) L10n.tr("%d min", minutes)
            else L10n.tr("%d min %d s", minutes, remainder)
        )
    }

    /// "5:45" · "21:30" — the stopwatch form, for anything sitting next to a number.
    fun clockText(seconds: Int): String {
        val s = maxOf(0, seconds)
        return "${s / 60}:" + (s % 60).toString().padStart(2, '0')
    }

    /// "≈21 min". TRUNCATES (integer division), deliberately: 1290 s rounds to 22 and
    /// would contradict every frozen copy string in the app. Under 60 s falls back to
    /// "N s", because "≈0 min" is not an estimate of anything.
    fun approxMinutes(seconds: Int): String {
        val s = maxOf(0, seconds)
        if (s < 60) return DisplayText.token(L10n.tr("%d s", s))
        return DisplayText.token(L10n.tr("≈%d min", s / 60))
    }

    // MARK: - The four frozen line builders

    /// "6 sets · 36 pulls · ≈21 min"
    fun summaryLine(plan: SessionPlan): String = DisplayText.dotted(
        L10n.tr("%s · %s · %s", setsText(plan), pullsText(plan), approxMinutes(totalSeconds(plan)))
    )

    /// "≈21 min · 36 pulls" — the nav subtitle, where the estimate comes FIRST because
    /// the commitment is the thing being decided while the chips are still one tap away.
    fun subtitleLine(plan: SessionPlan): String =
        DisplayText.dotted(L10n.tr("%s · %s", approxMinutes(totalSeconds(plan)), pullsText(plan)))

    /// "6 sets · 36 pulls · 21:30 in total" — the exact figure, not the estimate.
    fun totalsLine(plan: SessionPlan): String = DisplayText.dotted(
        L10n.tr("%s · %s · %s in total", setsText(plan), pullsText(plan), clockText(totalSeconds(plan)))
    )

    /// "18 pulls per side · 3:00 under tension per side". null when the mode has one
    /// side, so the copy drops "per side" instead of dividing by a hand that isn't there.
    fun perSideLine(plan: SessionPlan): String? {
        val reps = repsPerSide(plan) ?: return null
        val tension = tensionSecondsPerSide(plan) ?: return null
        return L10n.tr("%d pulls per side · %s under tension per side", reps, clockText(tension))
    }

    private fun setsText(plan: SessionPlan): String {
        val n = setCount(plan)
        val word = if (n == 1) L10n.tr("set") else L10n.tr("sets")
        return L10n.tr("%d %s", n, word)
    }

    private fun pullsText(plan: SessionPlan): String {
        val n = totalReps(plan)
        val word = if (n == 1) L10n.tr("pull") else L10n.tr("pulls")
        return L10n.tr("%d %s", n, word)
    }
}
