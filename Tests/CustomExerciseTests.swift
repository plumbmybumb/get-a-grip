// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import XCTest
@testable import Doigt

/// An exercise somebody named, stored as a grip position behind a tilde. The two fixtures
/// here are shared with the Kotlin twin (`CustomExerciseTests.kt`), and the storage half is
/// `CustomExerciseStorageTests.kt` over there.
final class CustomExerciseTests: XCTestCase {
    private let wrist = GripSpec(position: .exercise(named: "Wrist flexion")!)
    private let key = "20||~Wrist flexion"

    /// Scalar for scalar: `==` calls two spellings of one accent the same string.
    private func scalars(_ text: String?) -> [UInt32]? { text?.unicodeScalars.map(\.value) }

    private func fixture<T: Decodable>(_ path: String, as type: T.Type) throws -> T {
        let url = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("Fixtures").appendingPathComponent(path)
        return try JSONDecoder().decode(type, from: Data(contentsOf: url))
    }

    // MARK: - The name

    func testEveryDifficultNameIsCleanedAsTheSharedFixtureSays() throws {
        struct Case: Decodable { let name: String; let input: String; let clean: String? }
        let cases = try fixture("keys/exercise-names.json", as: [Case].self)
        XCTAssertGreaterThanOrEqual(cases.count, 60, "the fixture lost its cases")
        for row in cases {
            XCTAssertEqual(scalars(ExerciseName.cleaned(row.input)), scalars(row.clean ?? ""), row.name)
            let position = GripPosition.exercise(named: row.input)
            XCTAssertEqual(scalars(position?.rawValue), scalars(row.clean.map { "~" + $0 }), row.name)
            guard let clean = row.clean, let position else { continue }
            XCTAssertEqual(scalars(ExerciseName.cleaned(clean)), scalars(clean), "\(row.name): twice")
            XCTAssertLessThanOrEqual(clean.unicodeScalars.count, ExerciseName.maxScalars, row.name)
            XCTAssertEqual(scalars(position.exerciseName), scalars(clean), row.name)
            XCTAssertTrue(position.hasCleanName, row.name)
            // Only a name that was already clean is one another build may send.
            XCTAssertEqual(GripPosition("~" + row.input).hasCleanName,
                           scalars(row.input) == scalars(clean), row.name)
        }
    }

    // MARK: - The grip

    func testDecodingHealsAnExerciseWhateverAnOlderBuildWrote() throws {
        struct File: Decodable {
            struct Case: Decodable { let name: String; let input: String; let canonical: String; let key: String }
            let cases: [Case]
        }
        for row in try fixture("blob/ExerciseGrip.json", as: File.self).cases {
            let grip = try XCTUnwrap(BlobCodec.decode(GripSpec.self, from: Data(row.input.utf8)), row.name)
            XCTAssertEqual(scalars(grip.key), scalars(row.key), row.name)
            let written = try XCTUnwrap(BlobCodec.encode(grip))
            XCTAssertEqual(scalars(String(decoding: written, as: UTF8.self)), scalars(row.canonical), row.name)
        }
    }

    func testAnExerciseHasNoEdgeAndNoFingersThroughEveryDoor() {
        XCTAssertEqual(wrist.key, key)
        XCTAssertEqual(GripSpec(edgeMM: 35, fingers: .frontTwo, position: wrist.position), wrist)

        var grip = wrist
        grip.edgeMM = 8
        grip.fingers = [.index, .thumb]
        XCTAssertEqual(grip, wrist)

        var becomes = GripSpec(edgeMM: 12, fingers: .frontTwo, position: .pinch)
        becomes.position = wrist.position
        XCTAssertEqual(becomes, wrist)
        XCTAssertTrue(becomes.fingers.isEmpty)
    }

    func testLeavingAnExerciseGivesTheHandBack() {
        var grip = wrist
        grip.position = .halfCrimp
        XCTAssertEqual(grip, GripSpec())
        grip = wrist
        grip.position = .pinch
        XCTAssertEqual(grip.key, "20|IMRLT|pinch")
        XCTAssertEqual(GripSpec(edgeMM: 15, fingers: [], position: .openHand).key, "15|IMRL|openHand")
    }

    func testAnExerciseIsItsNameInEveryForm() {
        XCTAssertEqual(wrist.position.name, "Wrist flexion")
        XCTAssertEqual(wrist.position.shortName, "Wrist flexion")
        for form in [wrist.line, wrist.displayName, wrist.shortName, wrist.spoken, AnalysisExport.gripCode(wrist)] {
            XCTAssertEqual(form, "Wrist flexion")
        }
        XCTAssertEqual(AnalysisExport.positionCode(wrist.position), "Wrist flexion")
        XCTAssertEqual(AnalysisExport.positionEnglish(wrist.position), "an exercise the climber named")
        XCTAssertNil(GripPosition.fingerCurl.exerciseName)
        XCTAssertFalse(GripPosition.halfCrimp.hasCleanName)
        XCTAssertFalse(GripPosition("~").hasCleanName)
    }

    func testAnExerciseHasNoSayInTheRoutinesEdge() {
        var plan = SessionPlan()
        plan.sets = [SetPlan(grip: wrist), SetPlan(grip: GripSpec(edgeMM: 15)), SetPlan(grip: wrist)]
        XCTAssertEqual(PlanMath.sharedEdgeMM(plan), 15)
        plan.sets = [SetPlan(grip: wrist)]
        XCTAssertNil(PlanMath.sharedEdgeMM(plan))
    }

    func testAnExercisesTargetComesFromItsOwnMaxOnly() {
        var plan = SessionPlan()
        plan.targetLoPercent = 0.5
        plan.targetHiPercent = 0.5
        let set = SetPlan(grip: wrist)
        var maxes = MaxTable()
        maxes.record(80, grip: GripSpec().key, side: .both)
        XCTAssertNil(PlanMath.targetBand(set, in: plan, side: .left, maxes: maxes))
        maxes.record(20, grip: wrist.key, side: .both)
        XCTAssertEqual(PlanMath.targetBand(set, in: plan, side: .left, maxes: maxes), 10...10)
    }

    // MARK: - The share code

    private func payload(_ draft: RoutineDraft) throws -> String {
        let fragment = try XCTUnwrap(RoutineShare.url(for: draft)?.fragment)
        var base64 = fragment.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while base64.count % 4 != 0 { base64 += "=" }
        let data = try XCTUnwrap(Data(base64Encoded: base64))
        return String(decoding: try (data as NSData).decompressed(using: .zlib) as Data, as: UTF8.self)
    }

    func testOnlyARoutineWithAnExerciseNeedsTheNewerVersion() throws {
        var draft = RoutineDraft.starter
        XCTAssertTrue(try payload(draft).hasSuffix(#""v":1}"#))
        // A set with no pulls travels too, and an older build would refuse its name.
        draft.plan.sets.append(SetPlan(grip: wrist, repsPerSide: 0))
        XCTAssertTrue(try payload(draft).hasSuffix(#""v":2}"#))

        let imported = try RoutineShare.draft(from: XCTUnwrap(RoutineShare.url(for: draft)))
        XCTAssertEqual(imported.plan.sets.last?.grip, wrist)
        draft.plan.sets.removeLast()
        XCTAssertEqual(RoutineShare.version(for: draft.plan), 1)
    }

    func testANameThatIsNotCleanMakesNoCode() {
        for raw in ["~", "~ Wrist", "~Front|back", "~Fle\u{301}chisseurs", "~Wrist\u{200F}",
                    "~" + String(repeating: "a", count: 33)] {
            var draft = RoutineDraft()
            draft.plan.sets = [SetPlan(grip: GripSpec(position: GripPosition(raw)))]
            XCTAssertNil(RoutineShare.url(for: draft), raw)
        }
    }
}

// MARK: - Storage

/// The key joins a pull to its max across every table, so it must come back the same from
/// each of them, and from a row an older build wrote.
@MainActor
final class CustomExerciseStorageTests: XCTestCase {
    private let wrist = GripSpec(position: .exercise(named: "Fl\u{E9}chisseurs / 2")!)
    private let key = "20||~Fl\u{E9}chisseurs / 2"

    /// Written by one context and read by another, so every value has been through the store.
    private func reopened<T: PersistentModel>(_ model: T) throws -> T {
        let configuration = ModelConfiguration("Exercises", schema: TestFixtures.schema,
                                               isStoredInMemoryOnly: true, allowsSave: true,
                                               cloudKitDatabase: .none)
        let container = try ModelContainer(for: TestFixtures.schema, configurations: [configuration])
        containers.append(container)
        container.mainContext.insert(model)
        try container.mainContext.save()
        return try XCTUnwrap(ModelContext(container).fetch(FetchDescriptor<T>()).first)
    }
    private var containers: [ModelContainer] = []

    private func rep(_ grip: GripSpec) -> RepSummary {
        RepSummary(setIndex: 0, repIndex: 0, side: .left, grip: grip, targetSeconds: 10,
                   heldSeconds: 10, peakKg: 12, avgKg: 11, outcome: .completed)
    }

    func testARoutineKeepsTheKey() throws {
        var draft = RoutineDraft()
        draft.plan.sets = [SetPlan(grip: wrist, repsPerSide: 4)]
        let stored = try reopened(SessionTemplate(draft: draft.normalized, sortIndex: 0))
        XCTAssertEqual(stored.plan.sets.map(\.grip.key), [key])
        XCTAssertEqual(PlanMath.sequence(for: stored.plan.executable).first?.grip, wrist)

        let older = SessionTemplate(draft: draft.normalized, sortIndex: 0)
        let text = String(decoding: older.setsData, as: UTF8.self)
        older.setsData = Data(text.replacingOccurrences(of: #""fingers":"""#, with: #""fingers":"IMRL""#).utf8)
        XCTAssertNotEqual(older.setsData, stored.setsData)
        XCTAssertEqual(try reopened(older).plan.sets.map(\.grip.key), [key])
    }

    func testAWorkoutKeepsTheKey() throws {
        var plan = SessionPlan()
        plan.sets = [SetPlan(grip: wrist)]
        let stored = try reopened(WorkoutLog(
            plan: plan, templateID: nil, templateName: "", sessionsPerDayTarget: 1,
            reps: [rep(wrist)], startedAt: .now, finishedAt: .now, day: DayStamp(raw: 20_000)))
        XCTAssertEqual(stored.reps.map(\.grip.key), [key])
        XCTAssertEqual(stored.plan?.sets.map(\.grip.key), [key])
    }

    func testAMaxKeepsTheKeyAlsoWhenAnOlderBuildWroteItsRow() throws {
        let stored = try reopened(MaxRecord(grip: wrist, kg: 20, source: .measured, side: .left))
        XCTAssertEqual(stored.fingersRaw, "")
        XCTAssertEqual(stored.maxKey, key + "|left")

        // Read as four fingers, then written back, there after an edit of the edge.
        for (fingers, edge) in [("IMRL", 20), ("IMRL", 35), ("IMT", 20)] {
            let older = MaxRecord(grip: wrist, kg: 25, source: .measured, side: .left,
                                  recordedAt: stored.recordedAt.addingTimeInterval(60))
            older.fingersRaw = fingers
            older.edgeMM = edge
            let read = try reopened(older)
            XCTAssertEqual(read.fingersRaw, fingers, "the row itself is left alone")
            XCTAssertEqual(read.grip, wrist)
            XCTAssertEqual([stored, read].newestPerGripAndHand().mapValues(\.kg), [key + "|left": 25])
        }
    }

    func testACriticalForceTestKeepsTheKeyAlsoWhenAnOlderBuildWroteItsRow() throws {
        let result = CriticalForceResult(protocolUsed: .standard, criticalForceKg: 9, wPrimeKgS: 400,
                                         peakKg: 19, endForceKg: nil, reps: [], criticalForceReps: 19...24)
        let record = CriticalForceRecord(grip: wrist, side: .right, result: result, trace: Data(),
                                         bodyMassKg: nil, maxAtTestKg: nil)
        XCTAssertEqual(try reopened(record).testKey, key + "|right")

        let older = CriticalForceRecord(grip: wrist, side: .right, result: result, trace: Data(),
                                        bodyMassKg: nil, maxAtTestKg: nil)
        older.fingersRaw = "IMRL"
        older.edgeMM = 15
        XCTAssertEqual(try reopened(older).testKey, key + "|right")
    }
}
