// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation
@testable import Doigt

/// The rows of `Fixtures/backup/sample.jsonl`, built from the app's own types the way the app
/// stores them. `BackupSample.kt` builds the same rows, and both must come out as that file.
enum BackupSample {
    static let now = Date(timeIntervalSince1970: 1_766_300_000.123)

    static let header = BackupHeader(exportedAt: now, profileName: "Zoé & Max 🧗", bodyMassKg: 68.45)

    static func id(_ number: Int) -> UUID {
        UUID(uuidString: "0BACC0DE-0000-4000-8000-" + String(format: "%012d", number))!
    }

    static func time(_ secondsAgo: Double) -> Date { now.addingTimeInterval(-secondsAgo) }

    static let wrist = GripSpec(position: .exercise(named: "Wrist flexion / 30°")!)

    static let plan: SessionPlan = {
        var first = SetPlan(id: id(901), grip: GripSpec(), repsPerSide: 3)
        first.targetLoPercent = 0.2
        first.targetHiPercent = 0.3
        first.targetMaxSeconds = 10
        first.targetBasisRaw = "criticalForce"
        var second = SetPlan(id: id(902), grip: GripSpec(edgeMM: 15, fingers: [.index, .middle, .thumb], position: .pinch),
                             repsPerSide: 100)
        second.holdSeconds = 1
        second.restSeconds = 0
        second.targetLoKg = 0
        second.targetHiKg = 12.345678901234567
        var third = SetPlan(id: id(903), grip: wrist, repsPerSide: 0)
        third.targetBasisRaw = "aWordFromLater2"
        var plan = SessionPlan(name: "Daily \"no-hangs\" / é", sets: [first, second, third])
        plan.startingHand = .right
        plan.thresholdKg = 0.1
        plan.pausesAboveTargetBand = false
        plan.targetLoPercent = 0.01
        plan.targetHiPercent = 1
        return plan
    }()

    static let pulls: [RepSummary] = (0..<4).map { (index: Int) -> RepSummary in
        var pull = RepSummary()
        pull.setIndex = index / 2
        pull.repIndex = index
        pull.side = index % 2 == 0 ? .left : .right
        pull.grip = index == 3 ? wrist : GripSpec()
        pull.heldSeconds = 10 + Double(index) / 3
        pull.peakKg = 20.1 * Double(index)
        pull.avgKg = Double(index) / 7
        pull.targetLoKg = index == 0 ? nil : 8.4
        pull.targetHiKg = index == 0 ? nil : 12.6
        pull.outcome = [.completed, .earlyRelease, .skipped, .completed][index]
        pull.startedElapsedSeconds = index == 0 ? nil : Double(index) * 1.1
        pull.endedElapsedSeconds = index == 0 ? nil : Double(index) * 1.1 + 0.00001
        return pull
    }

    static let routine = BackupRoutine(
        id: id(1), name: plan.name, handModeRaw: plan.handMode.rawValue, startingHandRaw: "right",
        holdSeconds: 10, restSeconds: 20, setBreakSeconds: 60, leadInSeconds: 5, thresholdKg: 0.1,
        waitForReleaseBeforeRest: true, pausesOutsideTargetBand: true, pausesAboveTargetBand: false,
        targetLoPercent: 0.17, targetHiPercent: 0.22, setsData: BlobCodec.encode(plan.sets)!,
        sessionsPerDay: 2, remindersData: Data("[480,1140]".utf8), parkedRemindersData: Data("[]".utf8),
        remindersEnabled: true, isOnDemand: false, sortIndex: 0,
        createdAt: time(86_400 * 300), updatedAt: time(0.5))

    /// Every optional column empty, and words from a later version.
    static let bareRoutine = BackupRoutine(
        id: id(2), name: "", handModeRaw: "aModeFromLater", startingHandRaw: "left",
        holdSeconds: 1, restSeconds: 0, setBreakSeconds: 0, leadInSeconds: 0, thresholdKg: 30,
        waitForReleaseBeforeRest: false, pausesOutsideTargetBand: false, pausesAboveTargetBand: true,
        targetLoPercent: nil, targetHiPercent: nil, setsData: Data(),
        sessionsPerDay: 1, remindersData: Data(), parkedRemindersData: Data(),
        remindersEnabled: false, isOnDemand: true, sortIndex: 1,
        createdAt: time(86_400 * 200), updatedAt: time(86_400))

    static let session = BackupWorkout(
        id: id(11), startedAt: time(7200), finishedAt: time(5939.877), dayKey: 20_442, templateID: id(1),
        templateName: plan.name, planData: BlobCodec.encode(plan)!, resultsData: BlobCodec.encode(pulls)!,
        sessionsPerDayTarget: 2, totalHeldSeconds: 42.123456789, peakKg: 60.3, avgKg: 0.1 + 0.2,
        completedReps: 2, plannedReps: 206, rpe: nil, fingerStrainRaw: nil, durationMinutes: nil,
        notes: "", kindRaw: SessionKind.hang.rawValue)

    static let climb = BackupWorkout(
        id: id(12), startedAt: time(3600), finishedAt: time(3600), dayKey: 20_442, templateID: nil,
        templateName: "Climbing", planData: BlobCodec.encode(SessionPlan(name: "Climbing"))!,
        resultsData: Data("[]".utf8), sessionsPerDayTarget: 1, totalHeldSeconds: 0, peakKg: 0, avgKg: 0,
        completedReps: 0, plannedReps: 0, rpe: 7, fingerStrainRaw: 3, durationMinutes: 95,
        notes: "Line one\n\tline \"two\" \\ é 日本 🧗‍♀️", kindRaw: SessionKind.climbLimit.rawValue)

    static let peak = BackupMax(
        id: id(21), edgeMM: 20, fingersRaw: "IMRL", positionRaw: "halfCrimp", kg: 48.35,
        recordedAt: time(86_400 * 30), sourceRaw: "measured", sideRaw: "left", note: "", durationSeconds: 0)

    static let exerciseMax = BackupMax(
        id: id(22), edgeMM: wrist.edgeMM, fingersRaw: wrist.fingers.token, positionRaw: wrist.position.rawValue,
        kg: 1000, recordedAt: time(86_400), sourceRaw: "manual", sideRaw: "both", note: "Cold", durationSeconds: 10)

    static let test: BackupCriticalForce = {
        let pulls = [
            CriticalForceRep(index: 0, meanKg: 30.123, peakKg: 35.5, endKg: 29.99, impulseKgS: 210.861,
                             coverage: 1, restLoadSeconds: 0.25),
            CriticalForceRep(index: 1, meanKg: nil, peakKg: 0, endKg: nil, impulseKgS: 0,
                             coverage: 1.0 / 3, restLoadSeconds: nil),
        ]
        let trace = CriticalForceTrace.encode((0..<30).map { CriticalForcePoint(t: Double($0) / 10, kg: Double($0) * 1.37) })
        return BackupCriticalForce(
            id: id(31), edgeMM: 20, fingersRaw: "IMRL", positionRaw: "halfCrimp", sideRaw: "right",
            recordedAt: time(43_200), protocolKey: "7:3x24", criticalForceKg: 18.25, wPrimeKgS: 1534.5,
            peakKg: 35.5, endForceKg: 17.9, repsRun: 24, restsKept: 22, restsTotal: 23,
            bodyMassKg: 68.45, maxAtTestKg: nil, repsData: BlobCodec.encode(pulls)!, traceData: trace, note: "")
    }()

    static let rows: [BackupRow] = [
        .routine(routine), .routine(bareRoutine), .workout(session), .workout(climb),
        .max(peak), .max(exerciseMax), .criticalForce(test),
    ]

    /// The whole file for `rows`, and how many did not go in.
    static func file(_ rows: [BackupRow], header: BackupHeader = header) -> (data: Data, leftOut: Int) {
        var writer = BackupWriter(header: header)
        var data = writer.firstLine
        for row in rows { data.append(writer.line(for: row) ?? Data()) }
        return (data + writer.lastLine, writer.leftOut)
    }
}
