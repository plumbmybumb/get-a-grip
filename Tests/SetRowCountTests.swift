// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation
import XCTest
@testable import Doigt

/// A set's row counts what was held against what the plan asked of that set, however far the
/// session got.
@MainActor
final class SetRowCountTests: XCTestCase {

    /// Three sets of 12, 8 and 4 pulls, a hand at a time.
    private var plan: SessionPlan {
        var plan = SessionPlan(name: "R", sets: [6, 4, 2].map { SetPlan(grip: GripSpec(), repsPerSide: $0) })
        plan.holdSeconds = 3
        plan.restSeconds = 5
        plan.setBreakSeconds = 10
        plan.leadInSeconds = 0
        return plan
    }

    /// Pulls recorded, then `after` seconds into what comes next, then the session is ended.
    private func session(_ plan: SessionPlan, stoppedAfter pulls: Int, plus after: Double = 0) -> [RepSummary] {
        var driver = SessionDriver(plan, timerOnly: true)
        driver.send(.start)
        for _ in 0..<10_000 where driver.runner.results.count < pulls { driver.wait(0.25) }
        driver.wait(after)
        driver.send(.abort)
        return driver.runner.results
    }

    private func rows(_ reps: [RepSummary], of plan: SessionPlan?) -> [String] {
        SessionSetBreakdown.rows(of: reps, planned: plan.map(PlanMath.setReps) ?? [])
            .map { "\($0.done)/\($0.count)" }
    }

    func testStoppedInARestAfterNineGoodPulls() {
        // The pull the rest was for is recorded as stopped, with nothing held.
        let reps = session(plan, stoppedAfter: 9, plus: 2)
        XCTAssertEqual(reps.map(\.outcome), Array(repeating: .completed, count: 9) + [.aborted])
        XCTAssertEqual(reps.last?.heldSeconds, 0)
        XCTAssertEqual(rows(reps, of: plan), ["9/12"])
    }

    func testStoppedInTheMiddleOfAPull() {
        let reps = session(plan, stoppedAfter: 9, plus: 6)
        XCTAssertEqual(reps.last?.outcome, .aborted)
        XCTAssertGreaterThan(reps.last?.heldSeconds ?? 0, 0)
        XCTAssertEqual(rows(reps, of: plan), ["9/12"])
    }

    func testStoppedInTheSecondOfThreeSets() {
        XCTAssertEqual(rows(session(plan, stoppedAfter: 15, plus: 1), of: plan), ["12/12", "3/8"])
    }

    func testAWholeSessionWithSetsOfDifferentSizes() {
        XCTAssertEqual(rows(session(plan, stoppedAfter: 24), of: plan), ["12/12", "8/8", "4/4"])
    }

    /// The rows add up to what the tile above them says.
    func testTheRowsCountWhatTheTileCounts() {
        for mode in HandMode.allCases {
            var plan = plan
            plan.handMode = mode
            let total = PlanMath.totalReps(plan)
            XCTAssertEqual(PlanMath.setReps(plan).reduce(0, +), total)
            let rows = SessionSetBreakdown.rows(of: session(plan, stoppedAfter: total), planned: PlanMath.setReps(plan))
            XCTAssertEqual(rows.map(\.count).reduce(0, +), total, "\(mode)")
        }
    }

    /// An emptied row is no set, and the ones after it keep their own counts.
    func testAnEmptySetIsNotOneOfThem() {
        var plan = plan
        plan.sets.insert(SetPlan(grip: GripSpec(), repsPerSide: 0), at: 0)
        XCTAssertEqual(rows(session(plan, stoppedAfter: 13, plus: 1), of: plan), ["12/12", "1/8"])
    }

    /// Matched by the set's own index, not by its place among the rows.
    func testASetThatLeftNothingBehindDoesNotMoveTheOthers() {
        let reps = session(plan, stoppedAfter: 15, plus: 1).filter { $0.setIndex == 1 }
        XCTAssertEqual(rows(reps, of: plan), ["3/8"])
    }

    func testWithoutAPlanTheRowCountsWhatWasReached() {
        XCTAssertEqual(rows(session(plan, stoppedAfter: 9, plus: 2), of: nil), ["9/10"])
    }

    func testAPlanThatAsksForLessNeverHidesAPull() {
        var shorter = plan
        shorter.sets = [SetPlan(grip: GripSpec(), repsPerSide: 2)]
        XCTAssertEqual(rows(session(plan, stoppedAfter: 15, plus: 1), of: shorter), ["12/12", "3/4"])
    }

    // MARK: - From a stored session

    func testHistoryReadsThePlanTheSessionWasStoredWith() {
        let reps = session(plan, stoppedAfter: 9, plus: 2)
        let log = WorkoutLog(plan: plan, templateID: nil, templateName: "R", sessionsPerDayTarget: 1, reps: reps,
                             startedAt: .now, finishedAt: .now, day: .today())
        func stored() -> [String] {
            let content = SessionDetailContent(log: log, name: "R", reps: log.reps, records: [])
            return SessionSetBreakdown.rows(of: content.reps, planned: content.setSizes).map { "\($0.done)/\($0.count)" }
        }
        XCTAssertEqual(stored(), ["9/12"])
        log.planData = Data("not a plan".utf8)
        XCTAssertNil(log.plan)
        XCTAssertEqual(stored(), ["9/10"], "by what was reached")
    }
}
