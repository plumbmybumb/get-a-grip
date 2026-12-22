// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest
@testable import Doigt

/// One target in kilograms for the whole routine (`docs/TARGET_BASIS.md`, section 2). It is
/// never stored as such: saving writes it onto the sets, opening the builder folds it back up.
final class RoutineKilogramTargetTests: XCTestCase {
    private let grip = GripSpec(edgeMM: 20, fingers: .four, position: .halfCrimp)
    private let other = GripSpec(edgeMM: 15, fingers: .frontTwo, position: .openHand)

    private func draft(_ sets: [SetPlan], lo: Double? = 10, hi: Double? = 15) -> RoutineDraft {
        var draft = RoutineDraft()
        draft.plan.sets = sets
        draft.plan.targetLoKg = lo
        draft.plan.targetHiKg = hi
        return draft
    }

    func testEverySetWithoutATargetTakesItAndOwnTargetsStillWin() {
        let percent = SetPlan(grip: grip, targetLoPercent: 0.5, targetHiPercent: 0.5)
        let plan = draft([SetPlan(grip: grip), SetPlan(grip: other),
                          SetPlan(grip: grip, targetLoKg: 6, targetHiKg: 8), percent]).plan
        XCTAssertEqual(PlanMath.targetBand(plan.sets[0], in: plan, maxKg: nil), 10...15)
        XCTAssertEqual(PlanMath.targetBand(plan.sets[1], in: plan, maxKg: 80), 10...15)
        XCTAssertEqual(PlanMath.targetBand(plan.sets[2], in: plan, maxKg: 80), 6...8)
        XCTAssertEqual(PlanMath.targetBand(plan.sets[3], in: plan, maxKg: 40), 20...20)
        XCTAssertNil(PlanMath.targetBand(plan.sets[3], in: plan, maxKg: nil),
                     "a percentage with no max is no target, never the routine's kilograms")
    }

    func testItNeedsNoMax() {
        let plan = draft([SetPlan(grip: grip), SetPlan(grip: other)]).plan
        XCTAssertEqual(PlanMath.missingBenchmarkGripCount(plan, maxes: MaxTable()), 0)
        XCTAssertEqual(PlanMath.untargetedGripCount(plan, maxes: MaxTable()), 0)
        XCTAssertTrue(PlanMath.missingReferences(plan, maxes: MaxTable(),
                                                 criticalForces: CriticalForceTable()).isEmpty)
        XCTAssertTrue(PlanMath.sequence(for: plan, maxes: MaxTable()).allSatisfy { $0.targetBand == 10...15 })
    }

    func testSavingWritesItOntoTheSetsAndLeavesNothingAtRoutineLevel() {
        let own = SetPlan(grip: grip, targetLoPercent: 0.4, targetHiPercent: 0.5)
        let saved = draft([SetPlan(grip: grip), own], lo: 15, hi: 10).normalized.plan
        XCTAssertNil(saved.targetBand)
        XCTAssertNil(saved.targetPercentBand)
        XCTAssertEqual(saved.sets[0].targetBand, 10...15)
        XCTAssertEqual(saved.sets[1].targetPercentBand, 0.4...0.5)
        XCTAssertNil(saved.sets[1].targetBand)
    }

    func testABandEverySetSharesOpensAsTheRoutines() {
        let original = draft([SetPlan(grip: grip), SetPlan(grip: other)])
        let saved = original.normalized
        let opened = BuilderDraftPreparation.promotingUniformBand(BuilderDraftPreparation.editable(saved))
        XCTAssertEqual(opened.plan.targetBand, 10...15)
        XCTAssertTrue(opened.plan.sets.allSatisfy { !$0.hasTarget })
        XCTAssertEqual(opened.normalized.plan, saved.plan, "opening and saving changes nothing")
        XCTAssertEqual(BuilderDraftPreparation.editable(opened).plan, saved.plan)
    }

    func testDifferentTargetsStayOnTheirSets() {
        var mixed = draft([SetPlan(grip: grip, targetLoKg: 10, targetHiKg: 15),
                           SetPlan(grip: grip, targetLoKg: 12, targetHiKg: 15)], lo: nil, hi: nil)
        XCTAssertEqual(BuilderDraftPreparation.promotingUniformBand(mixed).plan, mixed.plan)
        mixed.plan.sets[1] = SetPlan(grip: grip)
        XCTAssertEqual(BuilderDraftPreparation.promotingUniformBand(mixed).plan, mixed.plan,
                       "a set trained by feel is not given a target")
    }

    /// A draft put aside mid-build comes back as it was, sets or not.
    func testItSurvivesBeingPutAsideBeforeThereAreSets() throws {
        let draft = draft([])
        let data = try XCTUnwrap(BlobCodec.encode(draft))
        XCTAssertEqual(BlobCodec.decode(RoutineDraft.self, from: data)?.plan.targetBand, 10...15)
    }

    func testPoundsComeBackAsTheNumbersTyped() throws {
        let lo = WeightUnit.lb.toKg(25), hi = WeightUnit.lb.toKg(35)
        let saved = draft([SetPlan(grip: grip), SetPlan(grip: other)], lo: lo, hi: hi).normalized
        let data = try XCTUnwrap(BlobCodec.encode(saved.plan.sets))
        var reopened = saved
        reopened.plan.sets = try XCTUnwrap(BlobCodec.decode([SetPlan].self, from: data))
        let band = try XCTUnwrap(BuilderDraftPreparation.promotingUniformBand(reopened).plan.targetBand)
        XCTAssertEqual(WeightUnit.lb.bandText(band), WeightUnit.lb.bandText(lo...hi))
        XCTAssertEqual(WeightUnit.lb.fromKg(band.lowerBound), 25, accuracy: 1e-9)
    }
}
