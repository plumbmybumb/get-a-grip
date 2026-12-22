// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest
@testable import Doigt

/// "REP 3/6" is counted the way "per side" is typed: a left and a right are one rep when the
/// hands alternate, and each hand counts its own when they do not.
final class RepCounterTests: XCTestCase {

    private func plan(_ mode: HandMode, perSide: Int = 3, sets: Int = 1) -> SessionPlan {
        SessionPlan(sets: (0..<sets).map { SetPlan(repsPerSide: perSide - $0) }, handMode: mode,
                    holdSeconds: 2, restSeconds: 3, setBreakSeconds: 10, leadInSeconds: 1)
    }

    /// The rep at the start of every pull, without a gauge.
    private func numbers(_ plan: SessionPlan) -> [RepInSet?] {
        var session = SessionDriver(plan, timerOnly: true)
        session.send(.start)
        var out: [RepInSet?] = []
        for _ in 0..<4_000 where !session.runner.isFinished {
            session.wait(0.25)
            if session.cues.last == .repStarted, session.runner.heldSeconds == 0 { out.append(session.runner.repInSet) }
        }
        return out
    }

    func testEveryModeCountsPerSide() {
        func reps(_ numbers: [Int], of count: Int = 3) -> [RepInSet?] {
            numbers.map { RepInSet(number: $0, count: count) }
        }
        XCTAssertEqual(numbers(plan(.alternateEachRep)), reps([1, 1, 2, 2, 3, 3]))
        XCTAssertEqual(numbers(plan(.alternateRounds)), reps([1, 1, 2, 2, 3, 3]))
        XCTAssertEqual(numbers(plan(.alternateEachSet)), reps([1, 2, 3, 1, 2, 3]))
        XCTAssertEqual(numbers(plan(.bothHands)), reps([1, 2, 3]))
        XCTAssertEqual(numbers(plan(.alternateRounds, sets: 2)), reps([1, 1, 2, 2, 3, 3]) + reps([1, 1, 2, 2], of: 2))
    }

    func testItLooksForwardInARestAndNotAtLetGo() {
        var session = SessionDriver(plan(.alternateRounds, sets: 2))
        XCTAssertEqual(session.runner.repInSet, RepInSet(number: 1, count: 3), "connecting")
        XCTAssertEqual(session.runner.setNumber, 1, "and the set beside it")
        session.send(.start)
        XCTAssertEqual(session.runner.repInSet, RepInSet(number: 1, count: 3), "lead-in")
        session.wait(1)
        session.pull(); session.letGo()
        XCTAssertEqual(session.runner.repInSet, RepInSet(number: 1, count: 3), "the switch: right is rep 1 too")
        session.wait(3)
        session.pull()
        XCTAssertEqual(session.runner.repInSet, RepInSet(number: 1, count: 3), "at let go it has not moved on")
        session.letGo()
        XCTAssertEqual(session.runner.repInSet, RepInSet(number: 2, count: 3), "the rest is before rep 2")
        session.send(.pause)
        XCTAssertEqual(session.runner.repInSet, RepInSet(number: 2, count: 3))
        session.send(.resume)
        session.send(.skipSet)
        XCTAssertEqual(session.runner.repInSet, RepInSet(number: 1, count: 2))
        session.send(.abort)
        XCTAssertNil(session.runner.repInSet, "nothing left to count")
        XCTAssertNil(session.runner.setNumber)
    }

    func testAnEmptyRoutineHasNoRep() {
        XCTAssertNil(SessionRunner(plan: SessionPlan(sets: [])).repInSet)
        XCTAssertNil(SessionRunner(plan: SessionPlan(sets: [])).setNumber)
    }
}
