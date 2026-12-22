// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation
import SwiftData

/// One person's data out to a backup, and a backup into one person's data. Off the main
/// actor throughout, each time on a context of its own.
enum BackupTransfer {

    // MARK: - Out

    struct Export: Sendable {
        let file: URL
        /// Rows that could not go in. Say so.
        let leftOut: Int
    }

    /// The file stays until the next export: whoever it is being sent to may still be reading.
    @concurrent static func export(_ container: ModelContainer, header: BackupHeader,
                                   named name: String) async throws -> Export {
        let rows = try rows(in: container)
        let file = try emptyFolder("backup-export").appending(path: name)
        try Data().write(to: file)
        let handle = try FileHandle(forWritingTo: file)
        defer { try? handle.close() }
        var writer = BackupWriter(header: header)
        try handle.write(contentsOf: writer.firstLine)
        for row in rows {
            guard let line = autoreleasepool(invoking: { writer.line(for: row) }) else { continue }
            try handle.write(contentsOf: line)
        }
        try handle.write(contentsOf: writer.lastLine)
        return Export(file: file, leftOut: writer.leftOut)
    }

    /// Everything at once and as values, so that nothing written meanwhile can pull a row
    /// away. In the order both apps write.
    private static func rows(in container: ModelContainer) throws -> [BackupRow] {
        let context = ModelContext(container)
        // Newest first: a file keeps the first of an id, and iCloud can leave a routine here
        // twice with only one copy edited.
        let newest = FetchDescriptor<SessionTemplate>(sortBy: [SortDescriptor(\.updatedAt, order: .reverse)])
        let routines = try context.fetch(newest).map(BackupRoutine.init)
        let workouts = try context.fetch(FetchDescriptor<WorkoutLog>()).map(BackupWorkout.init)
        let maxes = try context.fetch(FetchDescriptor<MaxRecord>()).map(BackupMax.init)
        let tests = try context.fetch(FetchDescriptor<CriticalForceRecord>()).map(BackupCriticalForce.init)
        return inOrder(routines, \.createdAt, \.id).map(BackupRow.routine)
            + inOrder(workouts, \.startedAt, \.id).map(BackupRow.workout)
            + inOrder(maxes, \.recordedAt, \.id).map(BackupRow.max)
            + inOrder(tests, \.recordedAt, \.id).map(BackupRow.criticalForce)
    }

    private static func inOrder<Row>(_ rows: [Row], _ date: KeyPath<Row, Date>,
                                     _ id: KeyPath<Row, UUID>) -> [Row] {
        rows.map { (BackupFormat.millis($0[keyPath: date]), $0[keyPath: id].uuidString, $0) }
            .sorted { ($0.0, $0.1) < ($1.0, $1.1) }
            .map(\.2)
    }

    // MARK: - In

    /// A backup of our own copying, read once from end to end: it is whole, and this is what
    /// it holds.
    struct Checked: Sendable {
        let header: BackupHeader
        let counts: BackupCounts
        let skipped: Int

        fileprivate let file: URL
        /// Both readings are dated against it, or the second could refuse what the first took.
        fileprivate let now: Date

        func discard() { try? FileManager.default.removeItem(at: file) }
    }

    @concurrent static func check(_ picked: URL, now: Date = .now) async throws -> Checked {
        let file = try copy(of: picked)
        do {
            let reader = try reader(file, now)
            while try autoreleasepool(invoking: { try reader.next() }) != nil { try Task.checkCancellation() }
            return Checked(header: reader.header, counts: reader.counts, skipped: reader.skippedRows,
                           file: file, now: now)
        } catch {
            try? FileManager.default.removeItem(at: file)
            throw error
        }
    }

    struct Outcome: Equatable, Sendable {
        /// New here, or a routine that was newer than ours.
        var added = BackupCounts()
        var alreadyHere = 0
        /// Routines new here whose reminders were on in the file.
        var silenced = 0
    }

    /// By id: what is here stays, except a routine the file has a newer version of. One save
    /// at the very end, so a run that dies on the way has stored nothing.
    @concurrent static func store(_ backup: Checked, in container: ModelContainer) async throws -> Outcome {
        let context = ModelContext(container)
        context.autosaveEnabled = false
        let here: Here
        let routines: [UUID: [SessionTemplate]]
        do {
            here = try Here(container)
            routines = try Dictionary(grouping: context.fetch(FetchDescriptor<SessionTemplate>()), by: \.id)
        } catch { throw BackupProblem.couldNotSave }
        var newRoutines: [BackupRoutine] = []
        var outcome = Outcome()

        let reader = try reader(backup.file, backup.now)
        while let row = try autoreleasepool(invoking: { try reader.next() }) {
            var isNew = true
            switch row {
            case .routine(let row):
                if let ours = routines[row.id] {
                    let older = ours.filter { BackupFormat.isNewer(row.updatedAt, than: $0.updatedAt) }
                    for routine in older { routine.take(row) }
                    isNew = !older.isEmpty
                } else {
                    newRoutines.append(row)
                }
            case .workout(let row):
                isNew = !here.workouts.contains(row.id)
                if isNew { context.insert(WorkoutLog(row)) }
            case .max(let row):
                isNew = !here.maxes.contains(row.id)
                if isNew { context.insert(MaxRecord(row)) }
            case .criticalForce(let row):
                isNew = !here.tests.contains(row.id)
                if isNew { context.insert(CriticalForceRecord(row)) }
            }
            if isNew { outcome.added[row.kind] += 1 } else { outcome.alreadyHere += 1 }
        }

        // After the ones that are here, in the order they had where they came from.
        let next = (routines.values.joined().map(\.sortIndex).max() ?? -1) + 1
        newRoutines.sort { ($0.sortIndex, $0.createdAt, $0.id.uuidString) < ($1.sortIndex, $1.createdAt, $1.id.uuidString) }
        outcome.silenced = newRoutines.count(where: \.remindersEnabled)
        for (index, row) in newRoutines.enumerated() {
            context.insert(SessionTemplate(row, sortIndex: next + index))
        }
        if context.hasChanges {
            do { try context.save() } catch { throw BackupProblem.couldNotSave }
        }
        return outcome
    }

    /// The ids of what is only ever added to. Read on a context that is let go again, so that
    /// a long history is not carried through the save.
    private struct Here {
        let workouts, maxes, tests: Set<UUID>

        init(_ container: ModelContainer) throws {
            let context = ModelContext(container)
            func ids<Model: PersistentModel>(_ id: KeyPath<Model, UUID>) throws -> Set<UUID> {
                var all = FetchDescriptor<Model>()
                all.propertiesToFetch = [id]
                return try Set(context.fetch(all).map { $0[keyPath: id] })
            }
            workouts = try ids(\WorkoutLog.id)
            maxes = try ids(\MaxRecord.id)
            tests = try ids(\CriticalForceRecord.id)
        }
    }

    // MARK: - Files

    private static func reader(_ file: URL, _ now: Date) throws -> BackupReader {
        guard let stream = InputStream(url: file) else { throw CocoaError(.fileReadUnknown) }
        return try BackupReader(stream, now: now)
    }

    /// Ours to read twice: the picked file can change, move or lose its permission in between.
    private static func copy(of picked: URL) throws -> URL {
        let isScoped = picked.startAccessingSecurityScopedResource()
        defer { if isScoped { picked.stopAccessingSecurityScopedResource() } }
        let copy = try emptyFolder("backup-import").appending(path: UUID().uuidString)
        var refusal: NSError?
        var result = Result<Void, any Error>.success(())
        // Coordinated, because a file in somebody's cloud may still have to come down.
        NSFileCoordinator().coordinate(readingItemAt: picked, error: &refusal) { url in
            result = Result {
                let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
                guard size <= BackupFormat.maxFileBytes else { throw BackupRefusal.fileTooLarge }
                try FileManager.default.copyItem(at: url, to: copy)
            }
        }
        if let refusal { throw refusal }
        try result.get()
        return copy
    }

    /// One of each at a time, and whatever a killed run left is gone with it.
    private static func emptyFolder(_ name: String) throws -> URL {
        let folder = URL.temporaryDirectory.appending(path: name, directoryHint: .isDirectory)
        try? FileManager.default.removeItem(at: folder)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder
    }
}

/// Why nothing was imported.
enum BackupProblem: Error, Equatable {
    case couldNotRead, needsNewerApp, couldNotSave, iCloudNotFinished, noSharedStorage

    init(_ error: any Error) {
        self = switch error {
        case let problem as BackupProblem: problem
        case BackupRefusal.newerVersion: .needsNewerApp
        default: .couldNotRead
        }
    }

    var message: String {
        switch self {
        case .couldNotRead: String(localized: "Couldn't read this backup. Nothing was changed.")
        case .needsNewerApp:
            String(localized: "This backup needs a newer Get a Grip. Update the app to import it.")
        case .couldNotSave: String(localized: "Couldn't save. Try again.")
        case .iCloudNotFinished: String(localized: "iCloud is still downloading. Try again in a moment.")
        case .noSharedStorage: StorageMode.isolated.aboutLine
        }
    }
}
