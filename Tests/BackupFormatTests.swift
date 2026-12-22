// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest
@testable import Doigt

/// The backup file. `Fixtures/backup/` is shared with `BackupFormatTests.kt`: the sample is a
/// file both apps must write byte for byte, and the cases are what both must make of a line
/// or a file that is damaged, hostile or from a later version.
final class BackupFormatTests: XCTestCase {
    private static let fixtures = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent().deletingLastPathComponent()
        .appendingPathComponent("Fixtures/backup")

    // MARK: - Reading a whole file

    private struct Outcome: Equatable {
        var refusal: BackupRefusal?
        var header: BackupHeader?
        var rows: [BackupRow] = []
        var counts = BackupCounts()
        var skippedRows = 0
        var skippedFields = 0
    }

    private func read(_ data: Data, now: Date = BackupSample.now) throws -> Outcome {
        try read(InputStream(data: data), now: now)
    }

    private func read(_ stream: InputStream, now: Date = BackupSample.now) throws -> Outcome {
        var outcome = Outcome()
        do {
            let reader = try BackupReader(stream, now: now)
            outcome.header = reader.header
            while let row = try reader.next() { outcome.rows.append(row) }
            XCTAssertNil(try reader.next(), "the end stays the end")
            outcome.counts = reader.counts
            outcome.skippedRows = reader.skippedRows
            outcome.skippedFields = reader.skippedFields
        } catch let refusal as BackupRefusal {
            outcome.refusal = refusal
        }
        return outcome
    }

    private func text(_ data: Data?) -> String? { data.map { String(decoding: $0, as: UTF8.self) } }

    /// A last line that counts `rows` lines.
    private func end(_ rows: Int) -> String {
        #"{"criticalForce":0,"max":\#(rows),"routine":0,"type":"end","workout":0}"#
    }

    private var headerLine: String { text(BackupWriter(header: BackupSample.header).firstLine)! }

    // MARK: - The two platforms

    func testTheSampleIsWrittenByteForByte() throws {
        let expected = try Data(contentsOf: Self.fixtures.appendingPathComponent("sample.jsonl"))
        let file = BackupSample.file(BackupSample.rows)
        XCTAssertEqual(file.leftOut, 0)
        XCTAssertEqual(text(file.data), text(expected))
        XCTAssertEqual(file.data, expected)
    }

    func testTheSampleReadsBackAsItsRows() throws {
        let outcome = try read(Data(contentsOf: Self.fixtures.appendingPathComponent("sample.jsonl")))
        XCTAssertNil(outcome.refusal)
        XCTAssertEqual(outcome.counts, BackupCounts(routines: 2, workouts: 2, maxes: 2, criticalForces: 1))
        XCTAssertEqual(outcome.skippedRows + outcome.skippedFields, 0)
        XCTAssertEqual(outcome.header?.profileName, "Zoé & Max 🧗")
        XCTAssertEqual(outcome.header?.bodyMassKg, 68.45)
        // Milliseconds are what a file holds; the sample's own dates may carry more.
        XCTAssertEqual(outcome.rows.count, BackupSample.rows.count)
        XCTAssertEqual(BackupSample.file(outcome.rows).data, BackupSample.file(BackupSample.rows).data)
        guard case .workout(let session) = outcome.rows[2], case .criticalForce(let test) = outcome.rows[6]
        else { return XCTFail("the order changed") }
        XCTAssertEqual(session.planData, BackupSample.session.planData, "a blob comes back as the app writes it")
        XCTAssertEqual(BlobCodec.decodeArray(RepSummary.self, from: session.resultsData), BackupSample.pulls)
        XCTAssertEqual(test.traceData, BackupSample.test.traceData)
        XCTAssertNil(session.rpe)
    }

    private struct Cases: Decodable {
        struct Row: Decodable {
            let name, row, find, put: String
            /// What the line reads after a round trip, in the place of `put`. nil: skipped.
            let reads: String?
            let skippedFields: Int?
        }

        struct File: Decodable {
            let name: String
            /// "@name" is one of `lines`.
            let lines: [String]?
            let ending: String?
            let closed: Bool?
            let base64: Data?
            let refusal: String?
            let counts: [Int]?
            let skippedRows, skippedFields: Int?
            let profileName: String?
            let bodyMassKg: Double?
            /// Of the first routine's sets: an id, "new" or "none".
            let setIDs: [String]?
        }

        /// What all rows of a file may hold together: `most` times `element`, `each` in a row,
        /// where `put` has a `*`. A `#` in one is its number.
        struct Limit: Decodable {
            let name, row, find, put, element: String
            let each, most: Int
        }

        let now: Int64
        let lines: [String: String]
        let rows: [Row]
        let files: [File]
        let limits: [Limit]
    }

    private func cases() throws -> Cases {
        try JSONDecoder().decode(Cases.self, from: Data(contentsOf: Self.fixtures.appendingPathComponent("cases.json")))
    }

    func testEveryLineReadsAsTheSharedCasesSay() throws {
        let cases = try cases()
        let now = BackupFormat.date(millis: cases.now)
        XCTAssertGreaterThanOrEqual(cases.rows.count, 450, "the fixture lost its cases")
        for test in cases.rows {
            let base = try XCTUnwrap(cases.lines[test.row], test.name)
            let place = try XCTUnwrap(base.range(of: test.find, options: .literal), test.name)
            let line = base.replacingCharacters(in: place, with: test.put)
            let file = [cases.lines["header"]!, line, end(1), ""].joined(separator: "\n")
            let outcome = try read(Data(file.utf8), now: now)
            XCTAssertNil(outcome.refusal, test.name)
            guard let reads = test.reads else {
                XCTAssertEqual(outcome.skippedRows, 1, test.name)
                XCTAssertTrue(outcome.rows.isEmpty, test.name)
                continue
            }
            XCTAssertEqual(outcome.skippedFields, test.skippedFields ?? 0, test.name)
            guard let row = outcome.rows.first else { XCTFail("\(test.name): skipped"); continue }
            var writer = BackupWriter(header: BackupHeader(exportedAt: now))
            // As bytes: `==` calls two spellings of one accent the same string.
            let written = writer.line(for: row)
            XCTAssertTrue(written == Data((base.replacingCharacters(in: place, with: reads) + "\n").utf8),
                          "\(test.name): \(text(written) ?? "left out")")
        }
    }

    func testEveryFileReadsAsTheSharedCasesSay() throws {
        let cases = try cases()
        XCTAssertGreaterThanOrEqual(cases.files.count, 60, "the fixture lost its cases")
        for test in cases.files {
            let data: Data
            if let base64 = test.base64 {
                data = base64
            } else {
                let ending = test.ending ?? "\n"
                let lines = try XCTUnwrap(test.lines, test.name).map { $0.hasPrefix("@") ? cases.lines[String($0.dropFirst())] ?? $0 : $0 }
                data = Data((lines.joined(separator: ending) + (test.closed == false ? "" : ending)).utf8)
            }
            let outcome = try read(data, now: BackupFormat.date(millis: cases.now))
            XCTAssertEqual(outcome.refusal.map { "\($0)" }, test.refusal, test.name)
            guard test.refusal == nil else { continue }
            let counts = outcome.counts
            XCTAssertEqual([counts.routines, counts.workouts, counts.maxes, counts.criticalForces], test.counts, test.name)
            XCTAssertEqual(outcome.rows.count, counts.total, test.name)
            XCTAssertEqual(outcome.skippedRows, test.skippedRows, test.name)
            XCTAssertEqual(outcome.skippedFields, test.skippedFields, test.name)
            if test.name.contains("body weight") || test.name.contains("name to clean") {
                XCTAssertEqual(outcome.header?.profileName, test.profileName, test.name)
                XCTAssertEqual(outcome.header?.bodyMassKg, test.bodyMassKg, test.name)
            }
            guard let setIDs = test.setIDs else { continue }
            guard case .routine(let routine)? = outcome.rows.first,
                  let sets = try JSONSerialization.jsonObject(with: routine.setsData) as? [[String: Any]]
            else { XCTFail(test.name); continue }
            let ids = sets.map { $0["id"] as? String }
            XCTAssertEqual(ids.map { $0.map { setIDs.contains($0) ? $0 : "new" } ?? "none" }, setIDs, test.name)
            XCTAssertEqual(Set(ids).count, ids.count, test.name)
        }
    }

    func testAWholeFileHoldsNoMoreThanTheSharedCasesSay() throws {
        let cases = try cases()
        XCTAssertGreaterThanOrEqual(cases.limits.count, 8, "the fixture lost its cases")
        for test in cases.limits {
            let base = try XCTUnwrap(cases.lines[test.row], test.name)
            XCTAssertTrue(base.contains(test.find), test.name)
            func row(_ numbers: Range<Int>) -> String {
                let elements = numbers.map { test.element.replacingOccurrences(of: "#", with: "\($0)") }.joined(separator: ",")
                return base.replacingOccurrences(of: test.find, with: test.put.replacingOccurrences(of: "*", with: elements))
                    .replacingOccurrences(of: #""id":"[^"]*""#, with: #""id":"\#(BackupSample.id(numbers.lowerBound).uuidString)""#,
                                          options: .regularExpression)
            }
            func file(_ rows: [String]) -> Data {
                Data(([cases.lines["header"]!] + rows + [end(rows.count), ""]).joined(separator: "\n").utf8)
            }
            let rows = stride(from: 0, to: test.most, by: test.each).map { row($0..<$0 + test.each) }
            let oneMore = row(test.most..<test.most + 1)
            let full = try read(file(rows))
            XCTAssertNil(full.refusal, test.name)
            XCTAssertEqual(full.rows.count, rows.count, test.name)
            XCTAssertEqual(try read(file(rows + [oneMore])).refusal, .tooManyRows, test.name)
            // The writer leaves out what the reader would refuse the file for.
            let written = try BackupSample.file(full.rows + read(file([oneMore])).rows)
            XCTAssertEqual(written.leftOut, 1, test.name)
            XCTAssertEqual(try read(written.data).rows.count, rows.count, test.name)
        }
    }

    // MARK: - Limits too large for a fixture

    func testALineAtTheLimitIsReadAndOnePastItIsSkipped() throws {
        let row = try XCTUnwrap(cases().lines["max"])
        for (extra, expected) in [(0, 1), (1, 0)] {
            let line = row + String(repeating: " ", count: BackupFormat.maxLineBytes - row.utf8.count + extra)
            let outcome = try read(Data((headerLine + line + "\n" + end(1)).utf8))
            XCTAssertNil(outcome.refusal)
            XCTAssertEqual(outcome.counts.maxes, expected)
            XCTAssertEqual(outcome.skippedRows, 1 - expected)
        }
        let blank = String(repeating: " ", count: BackupFormat.maxLineBytes + 1)
        XCTAssertEqual(try read(Data((blank + "\n" + headerLine + end(0)).utf8)).refusal, .notABackup)
    }

    func testAFileAtTheLimitIsReadAndOneBytePastItIsRefused() throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID()).jsonl")
        defer { try? FileManager.default.removeItem(at: url) }
        let last = "\n" + end(1)
        for (extra, refusal) in [(0, nil), (1, BackupRefusal.fileTooLarge)] {
            // One endless line of nothing, which takes no room on disk.
            try Data(headerLine.utf8).write(to: url)
            let handle = try FileHandle(forWritingTo: url)
            try handle.seek(toOffset: UInt64(BackupFormat.maxFileBytes + extra - last.utf8.count))
            try handle.write(contentsOf: Data(last.utf8))
            try handle.close()
            let outcome = try read(XCTUnwrap(InputStream(url: url)))
            XCTAssertEqual(outcome.refusal, refusal)
            XCTAssertEqual(outcome.skippedRows, refusal == nil ? 1 : 0)
        }
    }

    func testOneRowPastTheLimitOfItsKindRefusesTheFile() throws {
        for (kind, limit) in [(BackupRow.Kind.routine, 200), (.workout, 20_000), (.max, 20_000), (.criticalForce, 2_000)] {
            XCTAssertEqual(kind.maxRows, limit)
            let line = #"{"type":"\#(kind.rawValue)"}"# + "\n"
            let full = headerLine + String(repeating: line, count: limit)
            let outcome = try read(Data((full + end(limit)).utf8))
            XCTAssertNil(outcome.refusal, "\(kind)")
            XCTAssertEqual(outcome.skippedRows, limit, "\(kind)")
            XCTAssertEqual(try read(Data((full + line + end(limit + 1)).utf8)).refusal, .tooManyRows, "\(kind)")
        }
    }

    func testANumberAtTheLimitIsReadAndALongerOneIsSkipped() throws {
        let row = try XCTUnwrap(cases().lines["max"])
        for (length, expected) in [(BackupFormat.maxNumberLength, 1), (BackupFormat.maxNumberLength + 1, 0), (500_000, 0)] {
            for number in ["40." + String(repeating: "0", count: length - 3), "4e" + String(repeating: "0", count: length - 3) + "1"] {
                let line = row.replacingOccurrences(of: #""kg":40"#, with: #""kg":\#(number)"#)
                let outcome = try read(Data((headerLine + line + "\n" + end(1)).utf8))
                XCTAssertEqual(outcome.counts.maxes, expected, "\(length)")
                XCTAssertEqual(outcome.skippedRows, 1 - expected, "\(length)")
            }
        }
    }

    func testPullsAtTheLimitAreKept() {
        func list(_ element: String, _ count: Int) -> Data {
            Data("[\(Array(repeating: element, count: count).joined(separator: ","))]".utf8)
        }
        for (extra, isKept) in [(0, true), (1, false)] {
            var writer = BackupWriter(header: BackupSample.header)
            var workout = BackupSample.session, test = BackupSample.test
            workout.resultsData = list("{}", BackupFormat.maxPulls + extra)
            test.repsData = list(#"{"coverage":0,"impulseKgS":0,"index":0,"peakKg":0}"#, BackupFormat.maxCriticalForcePulls + extra)
            XCTAssertEqual(writer.line(for: .workout(workout)) != nil, isKept)
            XCTAssertEqual(writer.line(for: .criticalForce(test)) != nil, isKept)
        }
    }

    func testATraceAtTheLimitIsKept() throws {
        for (count, isKept) in [(BackupFormat.maxTraceBytes, true), (BackupFormat.maxTraceBytes + 1, false)] {
            var row = BackupSample.test
            row.traceData = Data(repeating: 7, count: count)
            var writer = BackupWriter(header: BackupSample.header)
            XCTAssertEqual(writer.line(for: .criticalForce(row)) != nil, isKept)
        }
    }

    // MARK: - Damage

    func testAFileCutAnywhereIsRefused() throws {
        let whole = BackupSample.file(BackupSample.rows).data
        // Only the last line break can go.
        XCTAssertNil(try read(whole.dropLast()).refusal)
        for length in Array(stride(from: 0, to: whole.count - 1, by: 13)) + Array(whole.count - 80 ..< whole.count - 1) {
            XCTAssertNotNil(try read(whole.prefix(length)).refusal, "cut at \(length)")
        }
    }

    /// Whatever a changed byte does, nothing traps, and anything still accepted is something
    /// the writer would have written.
    func testChangedBytesNeverGetAnythingPastTheCheck() throws {
        var random = SplitMix(state: 16)
        let whole = [UInt8](BackupSample.file(BackupSample.rows).data)
        for _ in 0..<400 {
            var bytes = whole
            for _ in 0..<Int.random(in: 1...6, using: &random) {
                let at = Int.random(in: 0..<bytes.count, using: &random)
                switch Int.random(in: 0..<4, using: &random) {
                case 0: bytes[at] = UInt8.random(in: 0...255, using: &random)
                case 1: bytes[at] = "0123456789-.e\"{}[],:\\".utf8.randomElement(using: &random)!
                case 2: bytes.remove(at: at)
                default: bytes.insert(bytes[at], at: at)
                }
            }
            let outcome = try read(Data(bytes))
            let again = BackupSample.file(outcome.rows)
            XCTAssertEqual(again.leftOut, 0)
            XCTAssertEqual(try read(again.data).rows, outcome.rows)
        }
    }

    // MARK: - Writing

    func testARowThatCannotGoInIsCounted() throws {
        var writer = BackupWriter(header: BackupSample.header)
        XCTAssertNotNil(writer.line(for: .max(BackupSample.peak)))
        XCTAssertNil(writer.line(for: .max(BackupSample.peak)), "an id that already went in")
        var wrong = BackupSample.exerciseMax
        wrong.kg = .nan
        XCTAssertNil(writer.line(for: .max(wrong)))
        wrong.kg = .infinity
        XCTAssertNil(writer.line(for: .max(wrong)))
        var damaged = BackupSample.session
        damaged.resultsData = Data("[{".utf8)
        XCTAssertNil(writer.line(for: .workout(damaged)))
        damaged.resultsData = Data([0xFF, 0xFE])
        XCTAssertNil(writer.line(for: .workout(damaged)))
        var early = BackupSample.climb
        early.startedAt = .distantPast
        XCTAssertNil(writer.line(for: .workout(early)))
        XCTAssertEqual(writer.leftOut, 6)
        XCTAssertEqual(writer.counts, BackupCounts(maxes: 1))
        XCTAssertNotNil(writer.line(for: .workout(BackupSample.session)), "a refused row does not take its id")
        XCTAssertEqual(text(writer.lastLine), #"{"criticalForce":0,"max":1,"routine":0,"type":"end","workout":1}"# + "\n")
    }

    func testALongNameOrNoteIsCutAndNeverLosesTheRow() throws {
        var row = BackupSample.climb
        row.templateName = String(repeating: "a", count: 5_000)
        row.notes = String(repeating: "b", count: 50_000)
        let outcome = try read(BackupSample.file([.workout(row)]).data)
        guard case .workout(let read)? = outcome.rows.first else { return XCTFail("left out") }
        XCTAssertEqual(read.templateName.count, 60)
        XCTAssertEqual(read.notes.count, 2_000)
    }

    func testAFullFileLeavesRowsOutAndStaysReadable() throws {
        var writer = BackupWriter(header: BackupSample.header, maxBytes: 1_200)
        var file = writer.firstLine
        for index in 0..<20 {
            var row = BackupSample.peak
            row.id = BackupSample.id(index)
            file.append(writer.line(for: .max(row)) ?? Data())
        }
        file.append(writer.lastLine)
        XCTAssertLessThanOrEqual(file.count, 1_200)
        XCTAssertGreaterThan(writer.counts.maxes, 0)
        XCTAssertEqual(writer.counts.maxes + writer.leftOut, 20)
        XCTAssertEqual(try read(file).counts, writer.counts)
    }

    func testRoutinesPastTheLimitAreLeftOut() throws {
        var writer = BackupWriter(header: BackupSample.header)
        for index in 0...BackupRow.Kind.routine.maxRows {
            var row = BackupSample.bareRoutine
            row.id = BackupSample.id(index)
            _ = writer.line(for: .routine(row))
        }
        XCTAssertEqual(writer.counts.routines, 200)
        XCTAssertEqual(writer.leftOut, 1)
    }

    /// Somebody's odd weight or name is not a reason to have no backup.
    func testAHeaderIsAlwaysReadable() throws {
        for kg in [Double.nan, -1, 0, 4.9e-324, 0.009, 1000.5, .infinity] {
            let header = BackupHeader(exportedAt: BackupSample.now, profileName: " \n", bodyMassKg: kg)
            let outcome = try read(BackupSample.file([], header: header).data)
            XCTAssertEqual(outcome.header, BackupHeader(exportedAt: BackupFormat.date(millis: 1_766_300_000_123)))
        }
    }

    func testFieldsFromALaterVersionInAStoredBlobAreCounted() {
        var row = BackupSample.routine
        row.setsData = Data(#"[{"later":1,"grip":{"later":2}}]"#.utf8)
        var writer = BackupWriter(header: BackupSample.header)
        XCTAssertNotNil(writer.line(for: .routine(row)))
        XCTAssertEqual(writer.leftOutFields, 2)
        XCTAssertEqual(writer.leftOut, 0)
    }

    // MARK: - Dates

    func testMillisecondsSurviveADate() {
        for millis in Array(Int64(1_766_300_000_000)..<1_766_300_002_000) + stride(from: 1_420_070_400_000, to: 2_000_000_000_000, by: 86_399_977_001) {
            XCTAssertEqual(BackupFormat.millis(BackupFormat.date(millis: millis)), millis)
        }
        XCTAssertEqual(BackupFormat.millis(Date(timeIntervalSince1970: 1_766_300_000.1239)), 1_766_300_000_123)
        XCTAssertEqual(BackupFormat.millis(Date(timeIntervalSince1970: -0.0005)), -1)
        XCTAssertEqual(BackupFormat.millis(.distantPast), -62_135_769_600_000)
        XCTAssertEqual(BackupFormat.millis(Date(timeIntervalSince1970: .greatestFiniteMagnitude)), 0)
        XCTAssertEqual(BackupFormat.millis(Date(timeIntervalSince1970: .nan)), 0)
    }

    func testARoutineImportedWhereItWasMadeIsNotNewer() throws {
        let made = Date(timeIntervalSince1970: 1_766_299_999.123_456)
        var row = BackupSample.routine
        row.updatedAt = made
        guard case .routine(let read)? = try read(BackupSample.file([.routine(row)]).data).rows.first
        else { return XCTFail("left out") }
        XCTAssertFalse(BackupFormat.isNewer(read.updatedAt, than: made))
        XCTAssertFalse(BackupFormat.isNewer(made, than: read.updatedAt))
        XCTAssertTrue(BackupFormat.isNewer(read.updatedAt.addingTimeInterval(0.001), than: made))
    }

    // MARK: - Nothing forgotten

    /// A new field in a stored blob has to be added to the format too, or a backup drops it.
    func testTheFormatKnowsEveryFieldOfEveryBlob() {
        func stored(_ value: Any) -> Set<String> {
            Set(Mirror(reflecting: value).children.compactMap(\.label).map { $0 == "targetBasisRaw" ? "targetBasis" : $0 })
        }
        func known(_ fields: [BackupField]) -> Set<String> { Set(fields.map(\.name)) }
        XCTAssertEqual(known(BackupRule.gripFields), stored(GripSpec()))
        XCTAssertEqual(known(BackupRule.setFields), stored(SetPlan()))
        XCTAssertEqual(known(BackupRule.planFields), stored(SessionPlan()))
        XCTAssertEqual(known(BackupRule.pullFields), stored(RepSummary()))
        XCTAssertEqual(known(BackupRule.criticalForcePullFields), stored(CriticalForceRep(
            index: 0, meanKg: nil, peakKg: 0, endKg: nil, impulseKgS: 0, coverage: 0, restLoadSeconds: nil)))
    }

    func testARowHasAFieldForEveryProperty() {
        for row in BackupSample.rows {
            let value: Any = switch row {
            case .routine(let row): row
            case .workout(let row): row
            case .max(let row): row
            case .criticalForce(let row): row
            }
            XCTAssertEqual(Set(row.kind.fields.map(\.name)),
                           Set(Mirror(reflecting: value).children.compactMap(\.label)).union(["type"]), "\(row.kind)")
        }
    }
}

/// The same changes on every run.
private struct SplitMix: RandomNumberGenerator {
    var state: UInt64

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
}
