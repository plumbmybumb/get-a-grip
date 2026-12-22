// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import XCTest
@testable import Doigt

/// `BackupColumnsTests` holds the FILE to the stored columns; this holds the copy between the
/// two. A column that is in the file and never copied would come back as its default.
final class BackupRowsTests: XCTestCase {
    private func columns(_ row: Any) -> [String: String] {
        Dictionary(uniqueKeysWithValues: Mirror(reflecting: row).children.map {
            ($0.label!, ($0.value as? Data)?.base64EncodedString() ?? String(describing: $0.value))
        })
    }

    /// Every column of `row` is one the model has, holds something a new model would not, and
    /// is still there after a trip through one.
    private func check<Row: Equatable, Model: PersistentModel>(
        _ row: Row, _ fresh: Row, _ model: Model.Type, through: (Row) -> Row, line: UInt = #line
    ) throws {
        let stored = try XCTUnwrap(ProfileStorage.schema.entity(for: model)).storedProperties.map(\.name)
        let (values, defaults) = (columns(row), columns(fresh))
        XCTAssertEqual(Set(values.keys), Set(stored), line: line)
        for (column, value) in values { XCTAssertNotEqual(value, defaults[column], "\(column) proves nothing", line: line) }
        let back = columns(through(row))
        for column in stored { XCTAssertEqual(back[column], values[column], "\(column) was not copied", line: line) }
    }

    func testARoutineIsCopiedWhole() throws {
        var row = BackupSample.routine
        row.handModeRaw = "aModeFromLater"
        row.holdSeconds = 11
        row.restSeconds = 21
        row.setBreakSeconds = 61
        row.leadInSeconds = 6
        row.waitForReleaseBeforeRest = false
        row.pausesOutsideTargetBand = false
        row.sessionsPerDay = 3
        row.isOnDemand = true
        row.sortIndex = 4
        row.remindersData = Data("[420]".utf8)
        row.parkedRemindersData = Data("[600]".utf8)
        row.name = "Mornings"
        let fresh = BackupRoutine(SessionTemplate(draft: RoutineDraft(), sortIndex: 0))
        // Off in what comes in, whatever the file says, so it is what is copied OUT that is
        // checked for the switch.
        row.remindersEnabled = !fresh.remindersEnabled
        try check(row, fresh, SessionTemplate.self) {
            let model = SessionTemplate($0, sortIndex: $0.sortIndex)
            XCTAssertFalse(model.remindersEnabled)
            model.remindersEnabled = $0.remindersEnabled
            return BackupRoutine(model)
        }
    }

    func testAWorkoutIsCopiedWhole() throws {
        var row = BackupSample.session
        row.rpe = 7
        row.fingerStrainRaw = 3
        row.durationMinutes = 95
        row.notes = "Cold"
        row.kindRaw = "aKindFromLater"
        let fresh = BackupWorkout(WorkoutLog(plan: SessionPlan(), templateID: nil, templateName: "", sessionsPerDayTarget: 1,
                                             reps: [], startedAt: .now, finishedAt: .now, day: .today()))
        try check(row, fresh, WorkoutLog.self) { BackupWorkout(WorkoutLog($0)) }
    }

    func testAMaxIsCopiedWhole() throws {
        var row = BackupSample.exerciseMax
        row.edgeMM = 15
        row.fingersRaw = "IM"
        row.sideRaw = "right"
        row.sourceRaw = "measured"
        let fresh = BackupMax(MaxRecord(grip: GripSpec(), kg: 0, source: .manual))
        try check(row, fresh, MaxRecord.self) { BackupMax(MaxRecord($0)) }
    }

    func testACriticalForceTestIsCopiedWhole() throws {
        var row = BackupSample.test
        row.edgeMM = 15
        row.fingersRaw = "IM"
        row.positionRaw = "openHand"
        row.protocolKey = "10:5x12"
        row.maxAtTestKg = 41
        row.note = "Cold"
        let nothing = CriticalForceResult(protocolUsed: .standard, criticalForceKg: 0, wPrimeKgS: 0, peakKg: 0,
                                          endForceKg: nil, reps: [], criticalForceReps: 1...1)
        let fresh = BackupCriticalForce(CriticalForceRecord(grip: GripSpec(), side: .both, result: nothing, trace: Data(),
                                                            bodyMassKg: nil, maxAtTestKg: nil))
        try check(row, fresh, CriticalForceRecord.self) { BackupCriticalForce(CriticalForceRecord($0)) }
    }
}
