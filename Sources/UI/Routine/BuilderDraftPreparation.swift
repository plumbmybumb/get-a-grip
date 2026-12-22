// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

enum BuilderDraftPreparation {
    /// The editor only has per-set load controls. Materialize legacy inheritance in its
    /// local draft, preserving resolution and leaving storage unchanged until Save.
    static func editable(_ draft: RoutineDraft) -> RoutineDraft {
        if let band = draft.plan.targetBand { return editable(spreadingKilograms(band, over: draft)) }
        guard let band = draft.plan.targetPercentBand else { return draft }
        var result = draft
        result.plan.sets = draft.plan.sets.map { set in
            guard !set.hasTarget, !set.hasPercentTarget else { return set }
            var result = set
            result.targetLoPercent = band.lowerBound
            result.targetHiPercent = band.upperBound
            result.targetMaxSeconds = draft.plan.targetMaxSeconds
            // The basis travels with the band, or "80 % of critical force" would land on
            // the set as 80 % of max.
            result.targetBasisRaw = draft.plan.targetBasisRaw
            return result
        }
        result.plan.targetLoPercent = nil
        result.plan.targetHiPercent = nil
        result.plan.targetMaxSeconds = nil
        result.plan.targetBasisRaw = nil
        return result
    }

    private static func spreadingKilograms(_ band: ClosedRange<Double>, over draft: RoutineDraft) -> RoutineDraft {
        var result = draft
        result.plan.targetLoKg = nil
        result.plan.targetHiKg = nil
        for i in result.plan.sets.indices
        where !result.plan.sets[i].hasTarget && !result.plan.sets[i].hasPercentTarget {
            result.plan.sets[i].targetLoKg = band.lowerBound
            result.plan.sets[i].targetHiKg = band.upperBound
        }
        return result
    }
}

extension BuilderDraftPreparation {
    /// The builder's Rhythm page edits ONE routine-wide target. `editable` spreads a routine
    /// band onto the sets; when every set carries the same percentage, or the same
    /// kilograms, fold it back up so page 1 shows it. Resolution-preserving, and
    /// `RoutineDraft.normalized` demotes it again on Save.
    static func promotingUniformBand(_ draft: RoutineDraft) -> RoutineDraft {
        let sets = draft.plan.sets
        if draft.plan.targetBand == nil, draft.plan.targetPercentBand == nil,
           let band = sets.first?.targetBand,
           sets.allSatisfy({ $0.targetBand == band && !$0.hasPercentTarget }) {
            var result = draft
            result.plan.targetLoKg = band.lowerBound
            result.plan.targetHiKg = band.upperBound
            for i in result.plan.sets.indices {
                result.plan.sets[i].targetLoKg = nil
                result.plan.sets[i].targetHiKg = nil
            }
            return result
        }
        // The basis is part of the band: two sets at 90 % of different maxes do not share
        // one, and neither do 80 % of max and 80 % of critical force. Compared as the
        // RESOLVED basis, so a never-chosen raw (nil) and an explicit "max" agree.
        guard draft.plan.targetBand == nil, draft.plan.targetPercentBand == nil,
              let first = sets.first, let band = first.targetPercentBand,
              sets.allSatisfy({ !$0.hasTarget && $0.targetPercentBand == band
                                && $0.targetMaxSeconds == first.targetMaxSeconds
                                && $0.targetBasis == first.targetBasis }) else { return draft }
        var result = draft
        result.plan.targetLoPercent = band.lowerBound
        result.plan.targetHiPercent = band.upperBound
        result.plan.targetMaxSeconds = first.targetMaxSeconds
        result.plan.targetBasisRaw = first.targetBasisRaw
        result.plan.sets = sets.map { set in
            var s = set
            s.targetLoPercent = nil
            s.targetHiPercent = nil
            s.targetMaxSeconds = nil
            s.targetBasisRaw = nil
            return s
        }
        return result
    }
}
