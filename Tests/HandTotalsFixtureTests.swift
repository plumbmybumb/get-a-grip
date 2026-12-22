// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest
@testable import Doigt

/// The Left / Right card is `TrainingLoad.handTotals`. `Fixtures/trend/hand-totals.json`
/// holds the vectors both engines must reproduce (the Kotlin reader is
/// `HandTotalsFixtureTests.kt`), read straight off the repository like `TopLoadFixtureTests`.
final class HandTotalsFixtureTests: XCTestCase {
    private struct File: Decodable {
        struct Rep: Decodable {
            let side: String
            let heldSeconds: Double
            let avgKg: Double
            let peakKg: Double
            let outcome: String
        }
        struct Hand: Decodable {
            let pulls: Int
            let seconds: Double
            let avgKg: Double?
            let peakKg: Double?
        }
        struct Pair: Decodable { let left: Hand; let right: Hand }
        struct Case: Decodable { let name: String; let reps: [Rep]; let expect: Pair? }
        let cases: [Case]
    }

    private static let fixture = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent()
        .deletingLastPathComponent()
        .appendingPathComponent("Fixtures/trend/hand-totals.json")

    private func reps(_ vector: File.Case) throws -> [RepSummary] {
        try vector.reps.map { rep in
            var summary = RepSummary()
            summary.side = try XCTUnwrap(Side(rawValue: rep.side), vector.name)
            summary.heldSeconds = rep.heldSeconds
            summary.avgKg = rep.avgKg
            summary.peakKg = rep.peakKg
            summary.outcome = try XCTUnwrap(RepOutcome(rawValue: rep.outcome), vector.name)
            return summary
        }
    }

    private func check(_ actual: HandTotals, _ expected: File.Hand, _ name: String) throws {
        XCTAssertEqual(actual.pulls, expected.pulls, name)
        XCTAssertEqual(actual.seconds, expected.seconds, accuracy: 1e-9, name)
        for (value, want) in [(actual.avgKg, expected.avgKg), (actual.peakKg, expected.peakKg)] {
            if let want {
                XCTAssertEqual(try XCTUnwrap(value, name), want, accuracy: 1e-9, name)
            } else {
                XCTAssertNil(value, "\(name): blank, never a number")
            }
        }
    }

    func testHandTotalsMatchTheSharedFixture() throws {
        let file = try JSONDecoder().decode(File.self, from: Data(contentsOf: Self.fixture))
        XCTAssertGreaterThanOrEqual(file.cases.count, 13, "the fixture lost its cases")
        for vector in file.cases {
            let actual = TrainingLoad.handTotals(of: try reps(vector))
            guard let expected = vector.expect else {
                XCTAssertNil(actual, vector.name)
                continue
            }
            let pair = try XCTUnwrap(actual, vector.name)
            try check(pair.left, expected.left, "\(vector.name), left")
            try check(pair.right, expected.right, "\(vector.name), right")
        }
    }

    /// The two rows are the session's own cards, split: the log's pulls and time are their
    /// sum, its peak the higher of theirs.
    func testTheTwoHandsAddUpToTheSessionsOwnTotals() throws {
        let file = try JSONDecoder().decode(File.self, from: Data(contentsOf: Self.fixture))
        for vector in file.cases where vector.expect != nil && !vector.reps.contains(where: { $0.side == "both" }) {
            let reps = try reps(vector)
            let pair = try XCTUnwrap(TrainingLoad.handTotals(of: reps), vector.name)
            let log = WorkoutLog(plan: SessionPlan(), templateID: nil, templateName: "R",
                                 sessionsPerDayTarget: 1, reps: reps, startedAt: .now, finishedAt: .now,
                                 day: DayStamp(raw: 20_000))
            XCTAssertEqual(pair.left.pulls + pair.right.pulls, log.completedReps, vector.name)
            XCTAssertEqual(pair.left.seconds + pair.right.seconds, log.totalHeldSeconds, accuracy: 1e-9, vector.name)
            XCTAssertEqual(max(pair.left.peakKg ?? 0, pair.right.peakKg ?? 0), log.peakKg, vector.name)
        }
    }
}
