// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation

/// One executable rep, fully resolved. EVERYTHING the app says about a routine — the
/// "≈21 min", the per-side totals, the row clocks, the order the runner executes — is
/// a fold over this ONE list. A parallel closed form would eventually disagree with the
/// runner, invisibly without a stopwatch.
struct RepSlot: Hashable, Sendable, Identifiable {
    /// Index into `plan.executable.sets` — NOT into the authored sets, so a zero-rep
    /// set can never shift what a logged rep points at.
    var setIndex: Int
    /// 0-based within its set, counting BOTH sides.
    var repIndex: Int
    var side: Side
    var grip: GripSpec
    var holdSeconds: Int
    /// The set's lead-in, on rep 0 only; 0 otherwise.
    var leadInBefore: Int
    /// The load to aim for in kilograms, ALREADY RESOLVED per hand by `PlanMath.sequence`
    /// against the max and critical force tables frozen at session start, so nothing
    /// downstream looks up either. nil when the set has no target or its grip has nothing
    /// on file to take the percentage of.
    var targetBand: ClosedRange<Double>? = nil
    /// The intra-set rest, the SET BREAK on a set's last rep, or 0 at the very end of
    /// the session — nobody rests after the last pull, and counting that rest would put
    /// a minute of nothing into every estimate.
    var restAfter: Int
    var isFirstOfSet: Bool
    var isLastOfSet: Bool

    var id: String { "\(setIndex).\(repIndex)" }
    var totalSeconds: Int { leadInBefore + holdSeconds + restAfter }
}

/// The routine's arithmetic and its frozen copy, as pure functions. No state, no
/// clock, no formatter that behaves differently in another locale.
enum PlanMath {

    // MARK: - Inheritance resolution

    /// The ONLY readers of `SetPlan.holdSeconds`. Everything else asks for the resolved
    /// value, so "nil means follow the routine" is expressed once.
    static func hold(_ set: SetPlan, in plan: SessionPlan) -> Int {
        set.holdSeconds ?? plan.holdSeconds
    }

    /// The ONLY readers of `SetPlan.restSeconds`.
    static func rest(_ set: SetPlan, in plan: SessionPlan) -> Int {
        set.restSeconds ?? plan.restSeconds
    }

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
    /// `targetBasis`; `referenceKg` picks it. nil collapses 2 and 4 to nothing rather than
    /// to a guess: there is no percentage of a number nobody has recorded, and inventing
    /// one would put a confident kilogram figure on a screen somebody trains against.
    static func targetBand(_ set: SetPlan, in plan: SessionPlan,
                           maxKg: Double?) -> ClosedRange<Double>? {
        if let explicit = targetKilograms(set, in: plan) { return explicit }
        guard let percent = targetPercent(set, in: plan),
              let maxKg, maxKg > 0 else { return nil }
        let lo = roundedToHalfKg(maxKg * percent.lowerBound)
        let hi = roundedToHalfKg(maxKg * percent.upperBound)
        return Swift.min(lo, hi)...Swift.max(lo, hi)
    }

    /// WHICH max a set's percentage is of: nil is the peak, otherwise a timed max of that
    /// many seconds. It travels WITH the percentage — the set's own when the set has its
    /// own band, the routine's when it inherits — so a band and its basis can never come
    /// from two different levels.
    ///
    /// nil too when the percentage is of CRITICAL FORCE: a CF has no length, and a stray
    /// length left beside it must never send a CF set looking up a timed max. Callers that
    /// print "peak" for nil ask `targetBasis` first.
    static func maxSeconds(_ set: SetPlan, in plan: SessionPlan) -> Int? {
        guard targetBasis(set, in: plan) == .max else { return nil }
        return set.targetPercentBand != nil ? set.targetMaxSeconds : plan.targetMaxSeconds
    }

    /// WHAT a set's percentage is of — max or critical force. It travels with the
    /// percentage like `maxSeconds`: the set's own basis when the set has its own band,
    /// the routine's when it inherits, so a band and its basis never come from two levels.
    static func targetBasis(_ set: SetPlan, in plan: SessionPlan) -> TargetBasis {
        set.targetPercentBand != nil ? set.targetBasis : plan.targetBasis
    }

    /// The number a set's percentage resolves against for one hand: the max (peak or
    /// timed, per `maxSeconds`) or the critical force, per `targetBasis`. Each table keeps
    /// its own rules and NEITHER falls back to the other: a missing CF is no target, never
    /// "the max will do" — 80 % of max is roughly twice 80 % of CF.
    static func referenceKg(_ set: SetPlan, in plan: SessionPlan, side: Side,
                            maxes: MaxTable, criticalForces: CriticalForceTable) -> Double? {
        switch targetBasis(set, in: plan) {
        case .max:
            maxes.max(grip: set.grip.key, side: side, seconds: maxSeconds(set, in: plan))
        case .criticalForce:
            criticalForces.criticalForce(grip: set.grip.key, side: side)
        }
    }

    /// The percentage band a set will USE, ignoring a kg band of its own — what the builder
    /// shows as "following the routine". nil when neither level sets one, or when what the
    /// routine sets is kilograms.
    static func targetPercent(_ set: SetPlan, in plan: SessionPlan) -> ClosedRange<Double>? {
        set.targetPercentBand ?? (plan.targetBand == nil ? plan.targetPercentBand : nil)
    }

    /// The kilograms a set will USE: its own, or the routine's when it has no target of its
    /// own. The set's own percentage outranks the routine's kilograms.
    static func targetKilograms(_ set: SetPlan, in plan: SessionPlan) -> ClosedRange<Double>? {
        set.targetBand ?? (set.targetPercentBand == nil ? plan.targetBand : nil)
    }

    /// The load for ONE rep, resolved against that rep's hand. A set covers both hands and
    /// they do not share a max, so this is computed per REP — see `sequence`. A kg band
    /// typed on the set or the routine stays hand-agnostic: splitting a typed 8 kg into 8.4 / 7.6 would
    /// second-guess a number a person typed. Per-hand loads come from percentages.
    static func targetBand(_ set: SetPlan, in plan: SessionPlan, side: Side, maxes: MaxTable,
                           criticalForces: CriticalForceTable = CriticalForceTable()) -> ClosedRange<Double>? {
        targetBand(set, in: plan, maxKg: referenceKg(set, in: plan, side: side, maxes: maxes,
                                                     criticalForces: criticalForces))
    }

    /// Bake every percentage target down to today's kilograms, keyed by each set's grip.
    ///
    /// A retained set-level utility; no current screen depends on it. NOT the
    /// session-start path: the runner freezes a MaxTable and `sequence` resolves each
    /// hand, whereas one band baked onto a set would hand both hands the same kilograms.
    /// Sets without a max keep no band; percentages stay untouched.
    static func resolvingTargets(_ plan: SessionPlan, maxes: MaxTable,
                                 criticalForces: CriticalForceTable = CriticalForceTable()) -> SessionPlan {
        var out = plan
        out.sets = plan.sets.map { set in
            var s = set
            guard let band = targetBand(set, in: plan, side: .both, maxes: maxes,
                                        criticalForces: criticalForces) else { return s }
            s.targetLoKg = band.lowerBound
            s.targetHiKg = band.upperBound
            return s
        }
        return out
    }

    /// THE single ×2 resolver: `repsPerSide × mode.sideCount`. Nowhere else in the app
    /// may multiply by a side count — that is how a routine quietly becomes twice as
    /// long as its own summary claims.
    static func repCount(_ set: SetPlan, mode: HandMode) -> Int {
        Swift.max(0, set.repsPerSide) * mode.sideCount
    }

    // MARK: - Sides

    /// Which hand pulls rep `r` of a set. `setIndex` is deliberately NOT a parameter:
    /// alternation RESETS to the start side at every set boundary, so the answer depends
    /// only on the position WITHIN the set, and a setIndex argument would be dead weight
    /// that invites someone to "use" it and break the rule.
    ///
    ///   `.alternateEachRep`, 3/side → L R L R L R (`.alternateRounds` the same)
    ///   `.alternateEachSet`, 3/side → L L L R R R
    ///   `.bothHands`,        3/side → B B B
    ///
    /// `startingHand: .right` mirrors the two alternating rows (R L R L R L, R R R L L L)
    /// and changes nothing under `.bothHands`.
    static func side(forRep r: Int, mode: HandMode, repsPerSide: Int,
                     startingHand: Side = .left) -> Side {
        let rep = Swift.max(0, r)
        let first = mode.startSide(startingHand: startingHand)
        switch mode {
        case .bothHands:
            return .both
        case .alternateEachRep, .alternateRounds:
            return rep.isMultiple(of: 2) ? first : first.other
        case .alternateEachSet:
            return rep < Swift.max(0, repsPerSide) ? first : first.other
        }
    }

    static func handSequence(_ set: SetPlan, in plan: SessionPlan) -> [Side] {
        (0..<repCount(set, mode: plan.handMode)).map {
            side(forRep: $0, mode: plan.handMode, repsPerSide: set.repsPerSide,
                 startingHand: plan.startingHand)
        }
    }

    // MARK: - Rests

    /// The least time between two pulls under `.alternateRounds` when there is no gauge: the
    /// next pull starts by itself, so the hands need a moment to swap, never longer than the
    /// rest. With a gauge a rested hand may pull as soon as the other has let go.
    static let handSwitchSeconds = 5

    /// The rest after one pull as the routine plans it. `rep` and `set` count the sets that
    /// run (`SessionPlan.executable`), like `RepSlot` and `RepSummary`.
    ///
    /// The last pull of a set is followed by the WHOLE set break, and the last pull of the
    /// session by nothing. `RepSlot.restAfter` is what is left of a break once the next
    /// set's lead-in is counted inside it (`breakRest`).
    static func gapAfter(rep: Int, set: Int, plan: SessionPlan, timerOnly: Bool = false) -> Int {
        let live = plan.executable
        let slots = sequence(for: live, timerOnly: timerOnly)
        return slots.firstIndex { $0.setIndex == set && $0.repIndex == rep }
            .map { gapAfter(slot: $0, of: slots, plan: live) } ?? 0
    }

    static func gapAfter(slot index: Int, of slots: [RepSlot], plan: SessionPlan) -> Int {
        guard index + 1 < slots.count else { return 0 }
        // The break as the routine states it, also where a lead-in is longer than it. Under
        // `.alternateRounds` it can be longer: the hand that starts the next set may still rest.
        if slots[index].isLastOfSet, plan.handMode != .alternateRounds { return plan.setBreakSeconds }
        return slots[index].restAfter + slots[index + 1].leadInBefore
    }

    /// The rest between two pulls of one set. Under `.alternateRounds` the typed rest belongs
    /// to a HAND and runs through the other hand's pull. The second hand comes in rested, so
    /// it follows at once; the first is then owed what its rest has left. A plan can only
    /// assume every pull takes exactly its hold: the runner goes by when each hand let go.
    private static func restWithin(_ set: SetPlan, afterRep rep: Int, in plan: SessionPlan,
                                   timerOnly: Bool) -> Int {
        let full = rest(set, in: plan)
        guard plan.handMode == .alternateRounds else { return full }
        let swap = timerOnly ? Swift.min(handSwitchSeconds, full) : 0
        return rep.isMultiple(of: 2) ? swap : Swift.max(swap, full - swap - hold(set, in: plan))
    }

    // MARK: - The sequence

    /// The whole session, rep by rep. Zero-rep sets are dropped ENTIRELY (no lead-in, no
    /// set break): an emptied row is not a pause.
    ///
    /// `maxes` and `criticalForces` make loads per-hand, since only a rep knows its hand.
    /// Callers that want the session's shape rather than its loads (totals, estimates) pass
    /// the empty defaults — and an empty CF table resolves every CF-based set to no target.
    static func sequence(for plan: SessionPlan, maxes: MaxTable = MaxTable(),
                         criticalForces: CriticalForceTable = CriticalForceTable(),
                         timerOnly: Bool = false) -> [RepSlot] {
        let live = plan.executable
        var slots: [RepSlot] = []
        for (setIndex, set) in live.sets.enumerated() {
            let reps = repCount(set, mode: live.handMode)
            guard reps > 0 else { continue }
            let holdSeconds = hold(set, in: live)
            let isLastSet = setIndex == live.sets.count - 1
            for repIndex in 0..<reps {
                let isFirst = repIndex == 0
                let isLast = repIndex == reps - 1
                let repSide = side(forRep: repIndex, mode: live.handMode,
                                   repsPerSide: set.repsPerSide,
                                   startingHand: live.startingHand)
                slots.append(RepSlot(
                    setIndex: setIndex,
                    repIndex: repIndex,
                    side: repSide,
                    grip: set.grip,
                    holdSeconds: holdSeconds,
                    leadInBefore: isFirst ? live.leadInSeconds : 0,
                    // A band already BAKED onto the set wins: it is either a number the
                    // user typed or one `resolvingTargets` froze, and both outrank a
                    // fresh lookup. Otherwise resolve for THIS hand.
                    targetBand: set.targetBand
                        ?? targetBand(set, in: live, side: repSide, maxes: maxes,
                                      criticalForces: criticalForces),
                    restAfter: isLast ? (isLastSet ? 0 : breakRest(live))
                        : restWithin(set, afterRep: repIndex, in: live, timerOnly: timerOnly),
                    isFirstOfSet: isFirst,
                    isLastOfSet: isLast))
            }
        }
        if live.handMode == .alternateRounds { planHandRests(&slots, in: live, timerOnly: timerOnly) }
        return slots
    }

    /// Each hand's rest walked through the whole session, across the set breaks too, by the rule
    /// the runner goes by: a hand is owed what its own rest has left.
    private static func planHandRests(_ slots: inout [RepSlot], in plan: SessionPlan, timerOnly: Bool) {
        var now = 0, leftRested = 0, rightRested = 0
        for index in slots.indices.dropLast() {
            let slot = slots[index], next = slots[index + 1]
            let full = rest(plan.sets[slot.setIndex], in: plan)
            now += slot.leadInBefore + slot.holdSeconds
            if slot.side == .left { leftRested = now + full } else { rightRested = now + full }
            var gap = Swift.max((next.side == .left ? leftRested : rightRested) - now,
                                timerOnly ? Swift.min(handSwitchSeconds, full) : 0)
            if slot.isLastOfSet { gap = Swift.max(gap, plan.setBreakSeconds) - next.leadInBefore }
            slots[index].restAfter = Swift.max(0, gap)
            now += slots[index].restAfter
        }
    }

    // MARK: - Totals

    /// The rest between two sets. The next set's lead-in counts down inside the break, so
    /// a 180 s break with a 5 s lead-in rests 175 s and then counts down 5. A lead-in longer
    /// than the break runs in full.
    static func breakRest(_ plan: SessionPlan) -> Int {
        Swift.max(0, plan.setBreakSeconds - plan.leadInSeconds)
    }

    /// One set, EXCLUDING its trailing break: `leadIn + reps·hold + the rests between them`.
    /// The break belongs to the gap between two sets, not to either of them, which is
    /// what makes the last set's row clock honest.
    static func setSeconds(_ set: SetPlan, in plan: SessionPlan, timerOnly: Bool = false) -> Int {
        let reps = repCount(set, mode: plan.handMode)
        guard reps > 0 else { return 0 }
        return (0..<reps - 1).reduce(plan.leadInSeconds + reps * hold(set, in: plan)) {
            $0 + restWithin(set, afterRep: $1, in: plan, timerOnly: timerOnly)
        }
    }

    /// Fold the same resolved set timing used by `sequence`, without allocating every
    /// pull just to show a builder total. Zero-pull sets contribute no lead-in or break.
    static func totalSeconds(_ plan: SessionPlan, timerOnly: Bool = false) -> Int {
        let live = plan.executable
        // A hand's rest runs on from one set into the next, so only the whole walk knows it.
        guard live.handMode != .alternateRounds else {
            return sequence(for: live, timerOnly: timerOnly).reduce(0) { $0 + $1.totalSeconds }
        }
        return live.sets.reduce(0) { $0 + setSeconds($1, in: live, timerOnly: timerOnly) }
            + max(0, live.sets.count - 1) * breakRest(live)
    }

    /// Time under tension across the whole session (both sides together).
    static func tensionSeconds(_ plan: SessionPlan) -> Int {
        plan.executable.sets.reduce(0) { $0 + repCount($1, mode: plan.handMode) * hold($1, in: plan) }
    }

    static func totalReps(_ plan: SessionPlan) -> Int {
        setReps(plan).reduce(0, +)
    }

    /// The same count, set by set. A recorded pull's `setIndex` is its place in here.
    static func setReps(_ plan: SessionPlan) -> [Int] {
        plan.executable.sets.map { repCount($0, mode: plan.handMode) }
    }

    static func setCount(_ plan: SessionPlan) -> Int {
        plan.executable.sets.count
    }

    /// nil when `handMode.sideCount == 1` — the copy then drops "per side" rather than
    /// lying about a division that did not happen.
    static func repsPerSide(_ plan: SessionPlan) -> Int? {
        let sides = plan.handMode.sideCount
        guard sides > 1 else { return nil }
        return totalReps(plan) / sides
    }

    static func tensionSecondsPerSide(_ plan: SessionPlan) -> Int? {
        let sides = plan.handMode.sideCount
        guard sides > 1 else { return nil }
        return tensionSeconds(plan) / sides
    }

    static func tensionSecondsPerSide(_ set: SetPlan, in plan: SessionPlan) -> Int? {
        tensionSecondsPerSide(set, mode: plan.handMode, resolvedHold: hold(set, in: plan))
    }

    /// The same figure for a caller that has already resolved the hold — the grip card,
    /// which deliberately does not hold a whole `SessionPlan`. Delegated to by the
    /// variant above, so the two can never drift.
    static func tensionSecondsPerSide(_ set: SetPlan, mode: HandMode,
                                      resolvedHold: Int) -> Int? {
        guard mode.sideCount > 1 else { return nil }
        return Swift.max(0, set.repsPerSide) * resolvedHold
    }

    /// The edge, only when every set agrees on one. nil → the meta line omits it rather
    /// than naming one of several. A custom exercise has no edge and no say in it.
    static func sharedEdgeMM(_ plan: SessionPlan) -> Int? {
        let edges = plan.executable.sets.filter { !$0.grip.position.isExercise }.map(\.grip.edgeMM)
        guard let first = edges.first, edges.allSatisfy({ $0 == first }) else { return nil }
        return first
    }

    // MARK: - Per-grip totals

    struct GripTotals: Hashable, Sendable {
        var grip: GripSpec
        /// Summed across every set using this grip, in reps PER SIDE.
        var repsPerSide: Int
        var totalReps: Int
        var tensionSeconds: Int

        /// Computed, never stored: a stored copy of derived copy is a second source of
        /// truth, and this one would be the string a user reads.
        var line: String {
            let sides = repsPerSide > 0 ? totalReps / repsPerSide : 1
            guard sides > 1 else {
                let pullWord = totalReps == 1 ? String(localized: "pull") : String(localized: "pulls")
                let pulls = String(localized: "\(totalReps) \(pullWord)")
                return String(localized: "\(pulls) · \(PlanMath.clockText(tensionSeconds)) under tension")
            }
            return String(localized: "\(repsPerSide) per side · \(PlanMath.clockText(tensionSeconds / sides)) under tension per side")
        }
    }

    /// Merged by CANONICAL KEY, in first-appearance order. Order is first-appearance and
    /// not sorted because the routine's own order is the thing the user recognises.
    static func gripTotals(_ plan: SessionPlan) -> [GripTotals] {
        let live = plan.executable
        var order: [String] = []
        var merged: [String: GripTotals] = [:]
        for set in live.sets {
            let reps = repCount(set, mode: live.handMode)
            guard reps > 0 else { continue }
            let key = set.grip.key
            let tension = reps * hold(set, in: live)
            if var existing = merged[key] {
                existing.repsPerSide += set.repsPerSide
                existing.totalReps += reps
                existing.tensionSeconds += tension
                merged[key] = existing
            } else {
                order.append(key)
                merged[key] = GripTotals(grip: set.grip,
                                         repsPerSide: set.repsPerSide,
                                         totalReps: reps,
                                         tensionSeconds: tension)
            }
        }
        return order.compactMap { merged[$0] }
    }

    // MARK: - Load

    /// nil when `maxKg <= 0`: there is no percentage of a max nobody has recorded, and
    /// a 0 % caption is worse than no caption.
    static func percentOfMax(_ kg: Double, maxKg: Double) -> Double? {
        guard maxKg > 0 else { return nil }
        return kg / maxKg
    }

    /// The Emil-Abrahamsson low-intensity band by default: 20–30 % of max.
    static func suggestedBand(maxKg: Double,
                              percent: ClosedRange<Double> = 0.20...0.30) -> ClosedRange<Double>? {
        guard maxKg > 0 else { return nil }
        let lo = roundedToHalfKg(maxKg * percent.lowerBound)
        let hi = roundedToHalfKg(maxKg * percent.upperBound)
        return Swift.min(lo, hi)...Swift.max(lo, hi)
    }

    /// Half-kilo steps, because that is the resolution a person can actually hold — and
    /// because a target of 7.3 kg reads as a measurement rather than as a suggestion.
    static func roundedToHalfKg(_ kg: Double) -> Double {
        (kg * 2).rounded() / 2
    }

    // MARK: - Per-hand loads, as words

    /// What this set asks of each hand: `"5.5–8.0 kg"` when the hands agree, and
    /// `"L 5.5–8.0 · R 5.0–7.5 kg"` when they do not. THE one place per-hand load copy is
    /// decided, so the builder, wrap-up and runner cannot disagree.
    ///
    /// nil when neither hand resolves — the caller then says "no max" rather than
    /// printing an empty band.
    static func targetText(_ set: SetPlan, in plan: SessionPlan, maxes: MaxTable,
                           criticalForces: CriticalForceTable = CriticalForceTable()) -> String? {
        // One side means the hands are on the edge together; there is no per-hand
        // question to answer and "L … · R …" would invent one.
        guard plan.handMode.sideCount > 1 else {
            return targetBand(set, in: plan, side: .both, maxes: maxes,
                              criticalForces: criticalForces).map { bandText($0) }
        }
        let left = targetBand(set, in: plan, side: .left, maxes: maxes, criticalForces: criticalForces)
        let right = targetBand(set, in: plan, side: .right, maxes: maxes, criticalForces: criticalForces)
        switch (left, right) {
        case (nil, nil):
            return nil
        case let (l?, r?) where l == r:
            return bandText(l)
        case let (l?, r?):
            return String(localized: "L \(bandText(l, withUnit: false)) · R \(bandText(r))")
        // Exactly one hand resolves (a one-handed max, no both-hands max). Name it: a bare
        // band would read as applying to both.
        case let (l?, nil):
            return String(localized: "L \(bandText(l))")
        case let (nil, r?):
            return String(localized: "R \(bandText(r))")
        }
    }

    /// True when this set will ask the two hands for different loads — what a caller
    /// checks before spending the width on two figures.
    static func targetDiffersByHand(_ set: SetPlan, in plan: SessionPlan, maxes: MaxTable,
                                    criticalForces: CriticalForceTable = CriticalForceTable()) -> Bool {
        guard plan.handMode.sideCount > 1 else { return false }
        return targetBand(set, in: plan, side: .left, maxes: maxes, criticalForces: criticalForces)
            != targetBand(set, in: plan, side: .right, maxes: maxes, criticalForces: criticalForces)
    }

    /// Distinct grips in the plan that cannot resolve a target for at least ONE hand.
    /// Per hand, not per grip: a left-only max leaves the right hand with nothing, and a
    /// count that missed it would report a fully-loaded routine that is half unloaded.
    ///
    /// Basis-aware: a set at "% of critical force" counts a hand with no CF on file, never
    /// a hand with no max.
    static func untargetedGripCount(_ plan: SessionPlan, maxes: MaxTable,
                                    criticalForces: CriticalForceTable = CriticalForceTable()) -> Int {
        let live = plan.executable
        var seen = Set<String>()
        var count = 0
        for set in live.sets where !seen.contains(set.grip.key) {
            let sides: [Side] = live.handMode.sideCount > 1 ? [.left, .right] : [.both]
            if sides.contains(where: { targetBand(set, in: live, side: $0, maxes: maxes,
                                                  criticalForces: criticalForces) == nil }) {
                seen.insert(set.grip.key)
                count += 1
            }
        }
        return count
    }

    /// Missing benchmarks only; explicit kg targets and deliberately untargeted sets do not qualify.
    static func missingBenchmarkGripCount(_ plan: SessionPlan, maxes: MaxTable,
                                          criticalForces: CriticalForceTable = CriticalForceTable()) -> Int {
        let live = plan.executable
        var percentagePlan = live
        percentagePlan.sets = live.sets.filter {
            $0.targetBand == nil && targetPercent($0, in: live) != nil
        }
        return untargetedGripCount(percentagePlan, maxes: maxes, criticalForces: criticalForces)
    }

    /// One (grip, hand, basis) a percentage target needs and nothing on file answers — what
    /// the builder names ("No critical force for 20 mm · 3 fingers · Half crimp · left").
    struct MissingReference: Hashable, Sendable {
        var grip: GripSpec
        var side: Side
        var basis: TargetBasis
        /// The timed-max length when `basis == .max` and the max is timed; nil otherwise.
        var maxSeconds: Int?
    }

    /// Every hand a percentage set asks for and cannot resolve, in plan order, each
    /// (grip, hand, basis, length) once. Kilogram sets and untargeted sets never qualify.
    /// The hands are the ones the set's reps actually use (`handSequence`), in order.
    static func missingReferences(_ plan: SessionPlan, maxes: MaxTable,
                                  criticalForces: CriticalForceTable) -> [MissingReference] {
        let live = plan.executable
        var seen = Set<String>()
        var out: [MissingReference] = []
        for set in live.sets where set.targetBand == nil && targetPercent(set, in: live) != nil {
            var sides: [Side] = []
            for side in handSequence(set, in: live) where !sides.contains(side) { sides.append(side) }
            let basis = targetBasis(set, in: live)
            let seconds = maxSeconds(set, in: live)
            for side in sides where referenceKg(set, in: live, side: side, maxes: maxes,
                                               criticalForces: criticalForces) == nil {
                let identity = "\(set.grip.key)|\(side.rawValue)|\(basis.rawValue)|\(seconds ?? 0)"
                guard seen.insert(identity).inserted else { continue }
                out.append(MissingReference(grip: set.grip, side: side, basis: basis, maxSeconds: seconds))
            }
        }
        return out
    }

    static func bandText(_ band: ClosedRange<Double>, withUnit: Bool = true) -> String {
        let lo = band.lowerBound.formatted(.number.precision(.fractionLength(1)))
        let hi = band.upperBound.formatted(.number.precision(.fractionLength(1)))
        return withUnit ? String(localized: "\(lo)–\(hi) kg") : "\(lo)–\(hi)"
    }

    // MARK: - Peak intensity

    /// How hard a routine PRESCRIBES, as four bands a card colours itself from (Nuri,
    /// 2026-08-17). The UI owns the colours; this decides only WHICH band, so the
    /// boundaries are pinned by a test. **0.30 is `light` and 0.80 is `nearMax`** —
    /// calling a max effort moderate is the harmful direction to be wrong in.
    enum IntensityBand: Hashable, Sendable {
        /// No set prescribes a load anything can resolve — NOT "easy". See
        /// `peakIntensity(of:maxes:)` for what makes a set contribute.
        case unknown
        /// ≤ 30 % of max: the Emil-Abrahamsson end of the range this app was built around.
        case light
        /// Between 30 % and 80 %, exclusive at both ends.
        case moderate
        /// ≥ 80 %, INCLUDING above 100 %: a percentage measured against a stale max is
        /// still a max effort, and clamping it would hide the one case worth seeing.
        case nearMax

        /// nil → `unknown`, which is the whole reason the fraction is an Optional: a
        /// routine that prescribes no load is not a light routine.
        static func band(for fraction: Double?) -> IntensityBand {
            // Named, because a NaN fails both comparisons below and would otherwise be
            // reported as `moderate` — a confident answer about nothing.
            guard let fraction, fraction.isFinite else { return .unknown }
            if fraction <= 0.30 { return .light }
            if fraction >= 0.80 { return .nearMax }
            return .moderate
        }
    }

    /// The hardest load this routine prescribes, as a fraction of max (`0.85` is 85 %) —
    /// the difference between the daily 20 % no-hangs and a max day, in one number.
    ///
    /// Per set, in `targetBand`'s OWN precedence, so it cannot disagree with the loads
    /// the runner prescribes:
    /// - **A kg band** is divided by the max of each hand the set's reps use
    ///   (`handSequence`, with `MaxTable`'s fallbacks; a `.both` rep never uses a
    ///   synthesised sum). The HIGHEST fraction wins: the weaker hand names the day.
    /// - **A percentage band** IS the intensity and needs no max.
    /// - **A percentage of CRITICAL FORCE** is restated against the PEAK max of each hand
    ///   (`percent × CF / peak`) and contributes only where BOTH are on file. Otherwise it
    ///   contributes nothing, so a CF routine with no tests reads `unknown` — the bleu rung,
    ///   as before — rather than its raw percentage: "80 %" of CF is a moderate load, and
    ///   colouring it as 80 % of max would cry wolf in red.
    ///
    /// A set that cannot resolve contributes NOTHING rather than blanking the answer;
    /// nil only when no set contributed (a routine trained by feel). The HI bound is the
    /// intensity; a lone endpoint normalizes to `lo...lo`. Nothing is clamped to 1.0: a
    /// 110 % prescription against a stale max belongs in `nearMax`, not hidden at 100 %.
    static func peakIntensity(of plan: SessionPlan, maxes: MaxTable,
                              criticalForces: CriticalForceTable = CriticalForceTable()) -> Double? {
        var peak: Double?
        // Only a finite fraction may raise the peak: a NaN wins no comparison, so an
        // unguarded max would keep it and poison the whole answer.
        func consider(_ fraction: Double) {
            guard fraction.isFinite else { return }
            peak = peak.map { Swift.max($0, fraction) } ?? fraction
        }
        // `executable`, like every other fold in this file: a zero-rep set is a row the
        // user has emptied out, and a band left on it prescribes nothing.
        let live = plan.executable
        for set in live.sets {
            if let kg = targetKilograms(set, in: live) {
                for side in Set(handSequence(set, in: live)) {
                    guard let maxKg = maxes.max(grip: set.grip.key, side: side),
                          maxKg > 0 else { continue }
                    consider(kg.upperBound / maxKg)
                }
            } else if let percent = targetPercent(set, in: live) {
                // A kg set never falls back to a percentage it also carries: a typed
                // number is never second-guessed by arithmetic.
                if targetBasis(set, in: live) == .criticalForce {
                    for side in Set(handSequence(set, in: live)) {
                        guard let cf = criticalForces.criticalForce(grip: set.grip.key, side: side),
                              let peakKg = maxes.max(grip: set.grip.key, side: side),
                              peakKg > 0 else { continue }
                        consider(percent.upperBound * cf / peakKg)
                    }
                } else if let seconds = maxSeconds(set, in: live) {
                    // 90 % of a 10 s max is NOT 90 % of a peak — the card would cry wolf.
                    // Restate it against the peak where both are on file; with no peak to
                    // compare, the set contributes nothing rather than a guess.
                    for side in Set(handSequence(set, in: live)) {
                        guard let timed = maxes.max(grip: set.grip.key, side: side, seconds: seconds),
                              let peakKg = maxes.max(grip: set.grip.key, side: side),
                              peakKg > 0 else { continue }
                        consider(percent.upperBound * timed / peakKg)
                    }
                } else {
                    consider(percent.upperBound)
                }
            }
        }
        return peak
    }

    // MARK: - Formatting

    /// "45 s" · "21 min 30 s" · "19 min". Hand-built rather than
    /// `DateComponentsFormatter`, which spells numbers out in some locales and drops the
    /// seconds component in others.
    static func durationText(_ seconds: Int) -> String {
        let s = Swift.max(0, seconds)
        guard s >= 60 else { return String(localized: "\(s) s") }
        let minutes = s / 60
        let remainder = s % 60
        return remainder == 0 ? String(localized: "\(minutes) min") : String(localized: "\(minutes) min \(remainder) s")
    }

    /// "5:45" · "21:30" — the stopwatch form, for anything sitting next to a number.
    static func clockText(_ seconds: Int) -> String {
        let s = Swift.max(0, seconds)
        return "\(s / 60):" + String(format: "%02d", s % 60)
    }

    /// "≈21 min". TRUNCATES (integer division), deliberately: 1290 s rounds to 22 and
    /// would contradict every frozen copy string in the app. Under 60 s falls back to
    /// "N s", because "≈0 min" is not an estimate of anything.
    static func approxMinutes(_ seconds: Int) -> String {
        let s = Swift.max(0, seconds)
        guard s >= 60 else { return String(localized: "\(s) s") }
        return String(localized: "≈\(s / 60) min")
    }

    // MARK: - The four frozen line builders

    /// "6 sets · 36 pulls · ≈21 min"
    static func summaryLine(_ plan: SessionPlan) -> String {
        String(localized: "\(setsText(plan)) · \(pullsText(plan)) · \(approxMinutes(totalSeconds(plan)))")
    }

    /// "≈21 min · 36 pulls" — the nav subtitle, where the estimate comes FIRST because
    /// the commitment is the thing being decided while the chips are still one tap away.
    static func subtitleLine(_ plan: SessionPlan) -> String {
        String(localized: "\(approxMinutes(totalSeconds(plan))) · \(pullsText(plan))")
    }

    /// "6 sets · 36 pulls · 21:30 in total" — the exact figure, not the estimate.
    static func totalsLine(_ plan: SessionPlan) -> String {
        String(localized: "\(setsText(plan)) · \(pullsText(plan)) · \(clockText(totalSeconds(plan))) in total")
    }

    /// "18 pulls per side · 3:00 under tension per side". nil when the mode has one
    /// side, so the copy drops "per side" instead of dividing by a hand that isn't there.
    static func perSideLine(_ plan: SessionPlan) -> String? {
        guard let reps = repsPerSide(plan), let tension = tensionSecondsPerSide(plan) else { return nil }
        return String(localized: "\(reps) pulls per side · \(clockText(tension)) under tension per side")
    }

    private static func setsText(_ plan: SessionPlan) -> String {
        let n = setCount(plan)
        let word = n == 1 ? String(localized: "set") : String(localized: "sets")
        return String(localized: "\(n) \(word)")
    }

    private static func pullsText(_ plan: SessionPlan) -> String {
        let n = totalReps(plan)
        let word = n == 1 ? String(localized: "pull") : String(localized: "pulls")
        return String(localized: "\(n) \(word)")
    }
}
