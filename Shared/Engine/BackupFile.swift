// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation

// MARK: - Out

/// Turns rows into the lines of a backup, each a `Data` with its line break:
///
///     var writer = BackupWriter(header: header)
///     write(writer.firstLine)
///     for row in rows { if let line = writer.line(for: row) { write(line) } }
///     write(writer.lastLine)
///
/// Both apps write routines (by `createdAt`), workouts (`startedAt`), maxes and critical force
/// tests (`recordedAt`), then by id: `BackupFormat.millis`, then `uuidString`, so that both
/// write one order. The reader takes any.
struct BackupWriter {
    let firstLine: Data
    /// What was written, and what the last line says.
    private(set) var counts = BackupCounts()
    /// Rows that failed the reader's own checks, came twice, or did not fit. Say so.
    private(set) var leftOut = 0
    /// Fields inside stored blobs that this version does not know.
    private(set) var leftOutFields = 0

    private var check: BackupCheck
    private var ids: [BackupRow.Kind: Set<UUID>] = [:]
    private var totals = BackupTotals()
    private var bytes: Int
    private let maxBytes: Int

    /// `header.exportedAt` is now: rows are dated against it. `maxBytes` is a test seam.
    init(header: BackupHeader, maxBytes: Int = BackupFormat.maxFileBytes) {
        var fields: [String: BackupJSON] = [
            "type": .text(BackupHeader.kind),
            "version": .whole(BackupFormat.version),
            "exportedAt": .time(header.exportedAt),
        ]
        // Neither is worth losing a backup over.
        let name = RoutineShare.sanitizedName(header.profileName ?? "")
        if !name.isEmpty { fields["profileName"] = .text(name) }
        if let kg = header.bodyMassKg, kg > 0, kg <= BackupFormat.maxKg { fields["bodyMassKg"] = .number(kg) }
        firstLine = BackupJSON.object(fields).line
        check = BackupCheck(now: header.exportedAt)
        bytes = firstLine.count
        self.maxBytes = maxBytes
    }

    /// nil, and counted, when the row cannot go in.
    mutating func line(for row: BackupRow) -> Data? {
        let kind = row.kind
        let extraBefore = check.extraFields
        guard counts[kind] < kind.maxRows, ids[kind]?.contains(row.id) != true,
              let json = try? row.json, let clean = check.object(json, kind.fields)
        else { leftOut += 1; return nil }
        let line = BackupJSON.object(clean).line
        guard line.count - 1 <= BackupFormat.maxLineBytes,
              bytes + line.count + Self.lastLineRoom <= maxBytes, totals.add(clean)
        else { leftOut += 1; return nil }
        bytes += line.count
        ids[kind, default: []].insert(row.id)
        counts[kind] += 1
        leftOutFields += check.extraFields - extraBefore
        return line
    }

    /// The counts, which are also how a reader knows the file is whole.
    var lastLine: Data {
        var fields: [String: BackupJSON] = ["type": .text(BackupReader.end)]
        for kind in BackupRow.Kind.allCases { fields[kind.rawValue] = .whole(counts[kind]) }
        return BackupJSON.object(fields).line
    }

    private static let lastLineRoom = 256
}

// MARK: - In

/// Reads a backup line by line, holding one line at a time:
///
///     let reader = try BackupReader(stream, now: now)      // reader.header
///     while let row = try reader.next() { … }              // nil: the file is whole
///
/// **Nothing is certain until `next()` has returned nil.** A file cut short is only known at
/// its end, so go through it once for the counts before anything is stored, and again, with
/// the same `now`, to store it. Any `BackupRefusal` is about the whole file.
final class BackupReader {
    let header: BackupHeader
    /// Rows returned so far.
    private(set) var counts = BackupCounts()
    /// Lines passed over: damaged, of an unknown kind, or an id that already came.
    private(set) var skippedRows = 0
    /// Unknown fields passed over inside the rows that were returned.
    private(set) var skippedFields = 0

    fileprivate static let end = "end"

    private var lines: BackupLines
    private let now: Date
    private var ids: [BackupRow.Kind: Set<UUID>] = [:]
    private var seen = BackupCounts()
    private var totals = BackupTotals()
    private var rowLines = 0
    private var isDone = false

    /// Opens `stream`. Throws a `BackupRefusal`, or the stream's own error.
    init(_ stream: InputStream, now: Date) throws {
        lines = BackupLines(stream)
        self.now = now
        guard case .text(let line)? = try lines.next(),
              let json = try? line.withUnsafeBufferPointer(BackupJSON.parse),
              case .object(let given) = json, given["type"] == .text(BackupHeader.kind),
              case .number(let version)? = given["version"], version == version.rounded(), version >= 1
        else { throw BackupRefusal.notABackup }
        // Before anything else in the line: a newer format may have reshaped the rest.
        guard version <= Double(BackupFormat.version) else { throw BackupRefusal.newerVersion }
        var check = BackupCheck(now: now)
        guard let fields = check.object(json, BackupHeader.fields) else { throw BackupRefusal.notABackup }
        skippedFields = check.extraFields
        let name = fields.string("profileName")
        header = BackupHeader(exportedAt: fields.date("exportedAt"),
                              profileName: name.isEmpty ? nil : name,
                              bodyMassKg: fields.optionalDouble("bodyMassKg").flatMap { $0 > 0 ? $0 : nil })
    }

    /// The next good row, or nil once the last line has been read and adds up.
    func next() throws -> BackupRow? {
        while !isDone {
            guard let line = try lines.next() else { throw BackupRefusal.incomplete }
            guard case .text(let bytes) = line,
                  let json = try? bytes.withUnsafeBufferPointer(BackupJSON.parse),
                  case .object(let given) = json, case .text(let type)? = given["type"]
            else { skip(); continue }
            if type == Self.end { try finish(given); break }
            guard let kind = BackupRow.Kind(rawValue: type) else { skip(); continue }

            seen[kind] += 1
            guard seen[kind] <= kind.maxRows else { throw BackupRefusal.tooManyRows }
            var check = BackupCheck(now: now)
            guard let fields = check.object(json, kind.fields) else { skip(); continue }
            let row = BackupRow(kind, fields)
            guard ids[kind, default: []].insert(row.id).inserted else { skip(); continue }
            guard totals.add(fields) else { throw BackupRefusal.tooManyRows }
            rowLines += 1
            counts[kind] += 1
            skippedFields += check.extraFields
            return row
        }
        return nil
    }

    private func skip() {
        rowLines += 1
        skippedRows += 1
    }

    /// Every number in the last line is a count of lines, those of a kind this app does not
    /// know included. Together they are every line since the first, or lines were lost.
    private func finish(_ given: [String: BackupJSON]) throws {
        let counts = given.compactMapValues { if case .number(let count) = $0 { count } else { nil } }
        guard BackupRow.Kind.allCases.allSatisfy({ counts[$0.rawValue] != nil }),
              counts.values.allSatisfy({ $0 >= 0 && $0 == $0.rounded() }),
              counts.values.reduce(0, +) == Double(rowLines), try lines.next() == nil
        else { throw BackupRefusal.incomplete }
        isDone = true
    }
}

/// What the rows of a file hold together, counted alike on the way out and on the way in.
private struct BackupTotals {
    private var sets = 0
    private var pulls = 0
    private var plannedSets = 0
    /// As written, because `==` calls two spellings of one accent the same name.
    private var grips: Set<Data> = []
    private var names: Set<Data> = []

    /// Adds a checked row, or adds nothing and is false when the file would hold too much.
    mutating func add(_ row: [String: BackupJSON]) -> Bool {
        let rowSets = row.objects("setsData"), rowPulls = row.objects("resultsData")
        let sets = sets + rowSets.count, pulls = pulls + rowPulls.count
        let plannedSets = plannedSets + row.object("planData").objects("sets").count
        var newGrips = Set((rowSets + rowPulls).compactMap { $0["grip"]?.data })
        if let edge = row["edgeMM"], let fingers = row["fingersRaw"], let position = row["positionRaw"] {
            newGrips.insert(BackupJSON.object(["edgeMM": edge, "fingers": fingers, "position": position]).data)
        }
        newGrips.subtract(grips)
        let name = row["templateID"] == nil ? row["templateName"]?.data : nil
        let newNames = Set([name].compactMap { $0 }).subtracting(names)
        guard sets <= BackupFormat.maxFileSets, pulls <= BackupFormat.maxFilePulls,
              plannedSets <= BackupFormat.maxFilePlannedSets,
              grips.count + newGrips.count <= BackupFormat.maxFileGrips,
              names.count + newNames.count <= BackupFormat.maxFileNames
        else { return false }
        (self.sets, self.pulls, self.plannedSets) = (sets, pulls, plannedSets)
        grips.formUnion(newGrips)
        names.formUnion(newNames)
        return true
    }
}

/// The lines of a stream, blank ones left out, a chunk and a line in memory at a time.
private struct BackupLines {
    enum Line: Equatable {
        case text([UInt8])
        /// Over the limit. Its bytes were let go as they came.
        case tooLong
    }

    private let stream: InputStream
    private var chunk = [UInt8](repeating: 0, count: 64 * 1024)
    private var at = 0
    private var filled = 0
    private var total = 0

    init(_ stream: InputStream) {
        self.stream = stream
        stream.open()
    }

    mutating func next() throws -> Line? {
        while true {
            var line: [UInt8] = []
            var isTooLong = false
            var isEnded = false
            while !isEnded {
                if at == filled {
                    try fill()
                    if filled == 0 { break }
                }
                let stop = lineBreak()
                isEnded = stop < filled
                if isTooLong || line.count + stop - at > BackupFormat.maxLineBytes {
                    isTooLong = true
                    line = []
                } else {
                    line.append(contentsOf: chunk[at..<stop])
                }
                at = isEnded ? stop + 1 : stop
            }
            if isTooLong { return .tooLong }
            if line.contains(where: { $0 != 0x20 && $0 != 0x09 && $0 != 0x0D }) { return .text(line) }
            // Blank, or the end of the file.
            if !isEnded { return nil }
        }
    }

    /// The next line break in the chunk, or its end.
    private func lineBreak() -> Int {
        chunk.withUnsafeBytes { bytes in
            memchr(bytes.baseAddress! + at, 0x0A, filled - at).map { bytes.baseAddress!.distance(to: $0) } ?? filled
        }
    }

    private mutating func fill() throws {
        let isFirst = total == 0
        at = 0
        // Filled to the brim, so that a mark at the front is never split across two reads.
        filled = 0
        while filled < chunk.count {
            let read = chunk.withUnsafeMutableBufferPointer {
                stream.read($0.baseAddress! + filled, maxLength: $0.count - filled)
            }
            guard read >= 0 else { throw stream.streamError ?? CocoaError(.fileReadUnknown) }
            if read == 0 { break }
            filled += read
        }
        total += filled
        guard total <= BackupFormat.maxFileBytes else { throw BackupRefusal.fileTooLarge }
        // Some editors put a byte order mark in front of a text file.
        if isFirst, filled >= 3, chunk[0] == 0xEF, chunk[1] == 0xBB, chunk[2] == 0xBF { at = 3 }
    }
}

// MARK: - Rows and JSON

private extension BackupJSON {
    var line: Data {
        var out: [UInt8] = []
        write(into: &out)
        out.append(0x0A)
        return Data(out)
    }

    static func time(_ date: Date) -> BackupJSON { .number(Double(BackupFormat.millis(date))) }
    static func id(_ id: UUID) -> BackupJSON { .text(id.uuidString) }

    /// A stored blob, or nil for an empty column, which is not in the file at all.
    static func blob(_ data: Data) throws -> BackupJSON? { data.isEmpty ? nil : try parse(data) }
}

/// Checked fields only: the fallbacks are for the compiler.
private extension [String: BackupJSON] {
    func string(_ key: String) -> String {
        if case .text(let text)? = self[key] { text } else { "" }
    }

    func optionalDouble(_ key: String) -> Double? {
        if case .number(let number)? = self[key] { number } else { nil }
    }

    func double(_ key: String) -> Double { optionalDouble(key) ?? 0 }
    func optionalInt(_ key: String) -> Int? { optionalDouble(key).map { Int(saturating: $0) } }
    func int(_ key: String) -> Int { optionalInt(key) ?? 0 }
    func bool(_ key: String) -> Bool { self[key] == .flag(true) }
    func date(_ key: String) -> Date { BackupFormat.date(millis: Int64(int(key))) }
    func optionalID(_ key: String) -> UUID? { UUID(uuidString: string(key)) }
    func id(_ key: String) -> UUID { optionalID(key) ?? UUID() }
    func blob(_ key: String) -> Data { self[key]?.data ?? Data() }

    func object(_ key: String) -> [String: BackupJSON] {
        if case .object(let members)? = self[key] { members } else { [:] }
    }

    func objects(_ key: String) -> [[String: BackupJSON]] {
        guard case .list(let elements)? = self[key] else { return [] }
        return elements.compactMap { if case .object(let members) = $0 { members } else { nil } }
    }

    /// The builder finds a set by its id, so one that already came gets a new one.
    func sets(_ key: String) -> Data {
        guard self[key] != nil else { return Data() }
        var ids: Set<UUID> = []
        return BackupJSON.list(objects(key).map { set in
            var set = set
            if let id = set.optionalID("id"), !ids.insert(id).inserted { set["id"] = .id(UUID()) }
            return .object(set)
        }).data
    }
}

private extension BackupRow {
    init(_ kind: Kind, _ fields: [String: BackupJSON]) {
        switch kind {
        case .routine: self = .routine(BackupRoutine(fields))
        case .workout: self = .workout(BackupWorkout(fields))
        case .max: self = .max(BackupMax(fields))
        case .criticalForce: self = .criticalForce(BackupCriticalForce(fields))
        }
    }

    /// Unchecked. Throws when a stored blob is not JSON.
    var json: BackupJSON {
        get throws {
            var columns: [String: BackupJSON?]
            switch self {
            case .routine(let row): columns = try row.columns
            case .workout(let row): columns = try row.columns
            case .max(let row): columns = row.columns
            case .criticalForce(let row): columns = try row.columns
            }
            columns["type"] = .text(kind.rawValue)
            return .object(columns.compactMapValues { $0 })
        }
    }
}

private extension BackupRoutine {
    init(_ fields: [String: BackupJSON]) {
        self.init(id: fields.id("id"),
                  name: fields.string("name"),
                  handModeRaw: fields.string("handModeRaw"),
                  startingHandRaw: fields.string("startingHandRaw"),
                  holdSeconds: fields.int("holdSeconds"),
                  restSeconds: fields.int("restSeconds"),
                  setBreakSeconds: fields.int("setBreakSeconds"),
                  leadInSeconds: fields.int("leadInSeconds"),
                  thresholdKg: fields.double("thresholdKg"),
                  waitForReleaseBeforeRest: fields.bool("waitForReleaseBeforeRest"),
                  pausesOutsideTargetBand: fields.bool("pausesOutsideTargetBand"),
                  pausesAboveTargetBand: fields.bool("pausesAboveTargetBand"),
                  targetLoPercent: fields.optionalDouble("targetLoPercent"),
                  targetHiPercent: fields.optionalDouble("targetHiPercent"),
                  setsData: fields.sets("setsData"),
                  sessionsPerDay: fields.int("sessionsPerDay"),
                  remindersData: fields.blob("remindersData"),
                  parkedRemindersData: fields.blob("parkedRemindersData"),
                  remindersEnabled: fields.bool("remindersEnabled"),
                  isOnDemand: fields.bool("isOnDemand"),
                  sortIndex: fields.int("sortIndex"),
                  createdAt: fields.date("createdAt"),
                  updatedAt: fields.date("updatedAt"))
    }

    var columns: [String: BackupJSON?] {
        get throws {
            ["id": .id(id),
             "name": .text(name),
             "handModeRaw": .text(handModeRaw),
             "startingHandRaw": .text(startingHandRaw),
             "holdSeconds": .whole(holdSeconds),
             "restSeconds": .whole(restSeconds),
             "setBreakSeconds": .whole(setBreakSeconds),
             "leadInSeconds": .whole(leadInSeconds),
             "thresholdKg": .number(thresholdKg),
             "waitForReleaseBeforeRest": .flag(waitForReleaseBeforeRest),
             "pausesOutsideTargetBand": .flag(pausesOutsideTargetBand),
             "pausesAboveTargetBand": .flag(pausesAboveTargetBand),
             "targetLoPercent": targetLoPercent.map(BackupJSON.number),
             "targetHiPercent": targetHiPercent.map(BackupJSON.number),
             "setsData": try .blob(setsData),
             "sessionsPerDay": .whole(sessionsPerDay),
             "remindersData": try .blob(remindersData),
             "parkedRemindersData": try .blob(parkedRemindersData),
             "remindersEnabled": .flag(remindersEnabled),
             "isOnDemand": .flag(isOnDemand),
             "sortIndex": .whole(sortIndex),
             "createdAt": .time(createdAt),
             "updatedAt": .time(updatedAt)]
        }
    }
}

private extension BackupWorkout {
    init(_ fields: [String: BackupJSON]) {
        self.init(id: fields.id("id"),
                  startedAt: fields.date("startedAt"),
                  finishedAt: fields.date("finishedAt"),
                  dayKey: fields.int("dayKey"),
                  templateID: fields.optionalID("templateID"),
                  templateName: fields.string("templateName"),
                  planData: fields.blob("planData"),
                  resultsData: fields.blob("resultsData"),
                  sessionsPerDayTarget: fields.int("sessionsPerDayTarget"),
                  totalHeldSeconds: fields.double("totalHeldSeconds"),
                  peakKg: fields.double("peakKg"),
                  avgKg: fields.double("avgKg"),
                  completedReps: fields.int("completedReps"),
                  plannedReps: fields.int("plannedReps"),
                  rpe: fields.optionalInt("rpe"),
                  fingerStrainRaw: fields.optionalInt("fingerStrainRaw"),
                  durationMinutes: fields.optionalInt("durationMinutes"),
                  notes: fields.string("notes"),
                  kindRaw: fields.string("kindRaw"))
    }

    var columns: [String: BackupJSON?] {
        get throws {
            ["id": .id(id),
             "startedAt": .time(startedAt),
             "finishedAt": .time(finishedAt),
             "dayKey": .whole(dayKey),
             "templateID": templateID.map(BackupJSON.id),
             "templateName": .text(templateName),
             "planData": try .blob(planData),
             "resultsData": try .blob(resultsData),
             "sessionsPerDayTarget": .whole(sessionsPerDayTarget),
             "totalHeldSeconds": .number(totalHeldSeconds),
             "peakKg": .number(peakKg),
             "avgKg": .number(avgKg),
             "completedReps": .whole(completedReps),
             "plannedReps": .whole(plannedReps),
             "rpe": rpe.map(BackupJSON.whole),
             "fingerStrainRaw": fingerStrainRaw.map(BackupJSON.whole),
             "durationMinutes": durationMinutes.map(BackupJSON.whole),
             "notes": .text(notes),
             "kindRaw": .text(kindRaw)]
        }
    }
}

private extension BackupMax {
    init(_ fields: [String: BackupJSON]) {
        self.init(id: fields.id("id"),
                  edgeMM: fields.int("edgeMM"),
                  fingersRaw: fields.string("fingersRaw"),
                  positionRaw: fields.string("positionRaw"),
                  kg: fields.double("kg"),
                  recordedAt: fields.date("recordedAt"),
                  sourceRaw: fields.string("sourceRaw"),
                  sideRaw: fields.string("sideRaw"),
                  note: fields.string("note"),
                  durationSeconds: fields.int("durationSeconds"))
    }

    var columns: [String: BackupJSON?] {
        ["id": .id(id),
         "edgeMM": .whole(edgeMM),
         "fingersRaw": .text(fingersRaw),
         "positionRaw": .text(positionRaw),
         "kg": .number(kg),
         "recordedAt": .time(recordedAt),
         "sourceRaw": .text(sourceRaw),
         "sideRaw": .text(sideRaw),
         "note": .text(note),
         "durationSeconds": .whole(durationSeconds)]
    }
}

private extension BackupCriticalForce {
    init(_ fields: [String: BackupJSON]) {
        self.init(id: fields.id("id"),
                  edgeMM: fields.int("edgeMM"),
                  fingersRaw: fields.string("fingersRaw"),
                  positionRaw: fields.string("positionRaw"),
                  sideRaw: fields.string("sideRaw"),
                  recordedAt: fields.date("recordedAt"),
                  protocolKey: fields.string("protocolKey"),
                  criticalForceKg: fields.double("criticalForceKg"),
                  wPrimeKgS: fields.double("wPrimeKgS"),
                  peakKg: fields.double("peakKg"),
                  endForceKg: fields.optionalDouble("endForceKg"),
                  repsRun: fields.int("repsRun"),
                  restsKept: fields.int("restsKept"),
                  restsTotal: fields.int("restsTotal"),
                  bodyMassKg: fields.optionalDouble("bodyMassKg"),
                  maxAtTestKg: fields.optionalDouble("maxAtTestKg"),
                  repsData: fields.blob("repsData"),
                  traceData: Data(base64Encoded: fields.string("traceData")) ?? Data(),
                  note: fields.string("note"))
    }

    var columns: [String: BackupJSON?] {
        get throws {
            ["id": .id(id),
             "edgeMM": .whole(edgeMM),
             "fingersRaw": .text(fingersRaw),
             "positionRaw": .text(positionRaw),
             "sideRaw": .text(sideRaw),
             "recordedAt": .time(recordedAt),
             "protocolKey": .text(protocolKey),
             "criticalForceKg": .number(criticalForceKg),
             "wPrimeKgS": .number(wPrimeKgS),
             "peakKg": .number(peakKg),
             "endForceKg": endForceKg.map(BackupJSON.number),
             "repsRun": .whole(repsRun),
             "restsKept": .whole(restsKept),
             "restsTotal": .whole(restsTotal),
             "bodyMassKg": bodyMassKg.map(BackupJSON.number),
             "maxAtTestKg": maxAtTestKg.map(BackupJSON.number),
             "repsData": try .blob(repsData),
             "traceData": traceData.isEmpty ? nil : .text(traceData.base64EncodedString()),
             "note": .text(note)]
        }
    }
}
