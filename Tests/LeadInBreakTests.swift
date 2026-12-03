// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 s0nia.

import XCTest
@testable import Doigt

/// The next set's lead-in counts down inside the break between sets.
final class LeadInBreakTests: XCTestCase {

    private func plan(setBreak: Int, leadIn: Int, sets: Int = 3) -> SessionPlan {
        var plan = SessionPlan()
        plan.handMode = .bothHands
        plan.holdSeconds = 10
        plan.restSeconds = 20
        plan.setBreakSeconds = setBreak
        plan.leadInSeconds = leadIn
        plan.sets = (0..<sets).map { _ in SetPlan(repsPerSide: 2) }
        return plan
    }

    func testTheLeadInComesOutOfTheBreak() {
        let slots = PlanMath.sequence(for: plan(setBreak: 180, leadIn: 5))
        let breaks = slots.filter { $0.isLastOfSet }.map(\.restAfter)
        XCTAssertEqual(breaks, [175, 175, 0])
        XCTAssertEqual(slots.filter { $0.isFirstOfSet }.map(\.leadInBefore), [5, 5, 5])
    }

    func testALeadInLongerThanTheBreakRunsInFull() {
        let slots = PlanMath.sequence(for: plan(setBreak: 3, leadIn: 5))
        XCTAssertEqual(slots.filter { $0.isLastOfSet }.map(\.restAfter), [0, 0, 0])
        XCTAssertEqual(slots.filter { $0.isFirstOfSet }.map(\.leadInBefore), [5, 5, 5])
    }

    func testNoLeadInLeavesTheBreakWhole() {
        let slots = PlanMath.sequence(for: plan(setBreak: 60, leadIn: 0))
        XCTAssertEqual(slots.filter { $0.isLastOfSet }.map(\.restAfter), [60, 60, 0])
    }

    func testTheTotalMatchesTheSequence() {
        for (setBreak, leadIn) in [(180, 5), (3, 5), (60, 0), (0, 10)] {
            let p = plan(setBreak: setBreak, leadIn: leadIn)
            XCTAssertEqual(PlanMath.totalSeconds(p),
                           PlanMath.sequence(for: p).reduce(0) { $0 + $1.totalSeconds },
                           "\(setBreak)/\(leadIn)")
        }
        // 3 sets of (5 + 10 + 20 + 10) and two 175 s breaks.
        XCTAssertEqual(PlanMath.totalSeconds(plan(setBreak: 180, leadIn: 5)), 3 * 45 + 2 * 175)
    }
}
