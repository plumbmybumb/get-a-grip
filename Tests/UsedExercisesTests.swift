// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import XCTest
@testable import Doigt

/// The names on offer beside the six grips, and what an exercise is left out of.
@MainActor
final class UsedExercisesTests: XCTestCase {
    private var container: ModelContainer!
    private var context: ModelContext { container.mainContext }
    private let start = Date(timeIntervalSince1970: 1_800_000_000)

    override func setUp() async throws {
        container = try ModelContainer(for: TestFixtures.schema, configurations: ModelConfiguration(
            schema: TestFixtures.schema, isStoredInMemoryOnly: true, cloudKitDatabase: .none))
    }

    private func exercise(_ name: String) -> GripSpec { GripSpec(position: .exercise(named: name)!) }

    private func addMax(_ grip: GripSpec, day: Int, kg: Double = 20) {
        context.insert(MaxRecord(grip: grip, kg: kg, source: .manual,
                                 recordedAt: start.addingTimeInterval(Double(day) * 86_400)))
    }

    private func addRoutine(_ grips: [GripSpec], day: Int) {
        var draft = RoutineDraft.blank(named: "Routine")
        draft.plan.sets = grips.map { SetPlan(grip: $0, repsPerSide: 3) }
        let routine = SessionTemplate(draft: draft, sortIndex: 0)
        routine.updatedAt = start.addingTimeInterval(Double(day) * 86_400)
        context.insert(routine)
    }

    private func names(alsoUsed: [GripPosition] = []) -> [String?] {
        UsedExercises.positions(in: context, alsoUsed: alsoUsed).map(\.exerciseName)
    }

    func testNamesComeFromEveryRecordThatHoldsOneNewestFirstAndOnce() {
        addMax(exercise("Wrist flexion"), day: 1)
        addMax(exercise("Wrist flexion"), day: 6)
        addMax(GripSpec(), day: 9)
        addRoutine([GripSpec(), exercise("Biceps curl"), exercise("Wrist flexion")], day: 4)
        context.insert(CriticalForceRecord(
            grip: exercise("Pronation"), side: .left,
            result: CriticalForceResult(protocolUsed: .standard, criticalForceKg: 5, wPrimeKgS: 50, peakKg: 12,
                                        endForceKg: nil, reps: [], criticalForceReps: 19...24),
            trace: Data(), bodyMassKg: nil, maxAtTestKg: nil, recordedAt: start.addingTimeInterval(5 * 86_400)))
        XCTAssertEqual(names(), ["Wrist flexion", "Pronation", "Biceps curl"])
    }

    func testAnEmptyStoreOffersNothing() {
        addMax(GripSpec(), day: 1)
        XCTAssertEqual(names(), [])
    }

    /// The routine being edited is not saved yet, so its own names come first.
    func testTheRoutineBeingEditedLeads() {
        addMax(exercise("Wrist flexion"), day: 1)
        XCTAssertEqual(names(alsoUsed: [.halfCrimp, exercise("Shoulder press").position]),
                       ["Shoulder press", "Wrist flexion"])
    }

    func testTwelveNamesAtMost() {
        for day in 1...15 { addMax(exercise("Exercise \(day)"), day: day) }
        XCTAssertEqual(names(), (4...15).reversed().map { "Exercise \($0)" })
    }

    /// Another build may have stored a name this one would write differently. It keeps its
    /// chip where it is used, and is not offered as something new.
    func testANameThatIsNotCleanIsNotOffered() {
        let record = MaxRecord(grip: GripSpec(), kg: 10, source: .manual)
        record.positionRaw = "~  Wrist  "
        context.insert(record)
        XCTAssertEqual(names(), [])
    }

    func testTheSharedCalendarsBestPullIsNeverAnExercise() {
        let curl = MaxRecord(grip: exercise("Biceps curl"), kg: 60, source: .manual)
        let crimp = MaxRecord(grip: GripSpec(), kg: 32, source: .manual)
        XCTAssertEqual(HistoryView.bestPull(in: [curl, crimp])?.grip, crimp.grip)
        XCTAssertNil(HistoryView.bestPull(in: [curl]))
    }
}
