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

    /// The file stays for whoever it is being sent to, until `discardExport`.
    @concurrent static func export(_ container: ModelContainer, header: BackupHeader,
                                   named name: String) async throws -> Export {
        let rows = try rows(in: container)
        let file = try emptyFolder(outgoing).appending(path: name)
        do {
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
        } catch {
            // Half of one fills a device that is full already.
            discardExport()
            throw error
        }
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
        /// Fields this app does not know and leaves out: a newer one wrote the file.
        let skippedFields: Int
        /// Routines that are here already, in an older version that an import replaces.
        let updates: Int

        fileprivate let file: URL
        /// Both readings are dated against it, or the second could refuse what the first took.
        fileprivate let now: Date

        func discard() { try? FileManager.default.removeItem(at: file) }
    }

    /// `container` is who would receive it. Nothing is written there.
    @concurrent static func check(_ picked: URL, for container: ModelContainer,
                                  now: Date = .now) async throws -> Checked {
        let file = try copy(of: picked)
        do {
            let context = ModelContext(container)
            // Only for what the sheet says: storing looks again.
            let ours = (try? routines(in: context)) ?? [:]
            var updates = 0
            let reader = try reader(file, now)
            while let row = try autoreleasepool(invoking: { try reader.next() }) {
                try Task.checkCancellation()
                if case .routine(let row) = row, !outdated(by: row, among: ours).isEmpty { updates += 1 }
            }
            return Checked(header: reader.header, counts: reader.counts, skipped: reader.skippedRows,
                           skippedFields: reader.skippedFields, updates: updates, file: file, now: now)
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
    @concurrent static func store(_ backup: Checked, in container: ModelContainer,
                                  freeSpace: @Sendable (URL) -> Int64? = BackupTransfer.freeSpace) async throws -> Outcome {
        guard hasRoom(for: backup, freeSpace) else { throw BackupProblem.notEnoughSpace }
        let context = ModelContext(container)
        context.autosaveEnabled = false
        let here: Here
        let routines: [UUID: [SessionTemplate]]
        do {
            here = try Here(container)
            routines = try self.routines(in: context)
        } catch { throw BackupProblem.couldNotSave }
        var newRoutines: [BackupRoutine] = []
        var outcome = Outcome()

        let reader = try reader(backup.file, backup.now)
        while let row = try autoreleasepool(invoking: { try reader.next() }) {
            var isNew = true
            switch row {
            case .routine(let row):
                if routines[row.id] != nil {
                    let older = outdated(by: row, among: routines)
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
            do { try context.save() } catch {
                throw hasRoom(for: backup, freeSpace) ? BackupProblem.couldNotSave : .notEnoughSpace
            }
        }
        return outcome
    }

    private static func routines(in context: ModelContext) throws -> [UUID: [SessionTemplate]] {
        try Dictionary(grouping: context.fetch(FetchDescriptor<SessionTemplate>()), by: \.id)
    }

    /// Those of ours that the file has a newer version of.
    private static func outdated(by row: BackupRoutine, among ours: [UUID: [SessionTemplate]]) -> [SessionTemplate] {
        (ours[row.id] ?? []).filter { BackupFormat.isNewer(row.updatedAt, than: $0.updatedAt) }
    }

    /// The rows are written twice, to the database's log and then into it, and a device filled
    /// to the brim is one where no database opens at the next launch.
    private static func hasRoom(for backup: Checked, _ freeSpace: (URL) -> Int64?) -> Bool {
        guard let size = try? backup.file.resourceValues(forKeys: [.fileSizeKey]).fileSize,
              let free = freeSpace(backup.file) else { return true }
        return free >= 3 * Int64(size)
    }

    /// With what the system would clear away for it. nil when it cannot say.
    static func freeSpace(at url: URL) -> Int64? {
        try? url.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
            .volumeAvailableCapacityForImportantUsage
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
        let copy = try emptyFolder(incoming).appending(path: UUID().uuidString)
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

    private static let outgoing = URL.temporaryDirectory.appending(path: "backup-export", directoryHint: .isDirectory)
    private static let incoming = URL.temporaryDirectory.appending(path: "backup-import", directoryHint: .isDirectory)

    /// One of each at a time.
    private static func emptyFolder(_ folder: URL) throws -> URL {
        try? FileManager.default.removeItem(at: folder)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder
    }

    /// Somebody's whole training, readable: here only for as long as it is being handed over.
    static func discardExport() { try? FileManager.default.removeItem(at: outgoing) }

    /// What a killed run left behind. Only at launch, and before a database is opened: on a
    /// full device these can be what leaves it no room to open.
    static func discardLeftovers() {
        discardExport()
        try? FileManager.default.removeItem(at: incoming)
    }
}

/// Why nothing was imported.
enum BackupProblem: Error, Equatable {
    case couldNotRead, needsNewerApp, couldNotSave, notEnoughSpace, iCloudNotFinished, noSharedStorage

    init(_ error: any Error) {
        self = switch error {
        case let problem as BackupProblem: problem
        case BackupRefusal.newerVersion: .needsNewerApp
        case CocoaError.fileWriteOutOfSpace: .notEnoughSpace
        default: .couldNotRead
        }
    }

    var message: String {
        switch self {
        case .couldNotRead: String(localized: "Couldn't read this backup. Nothing was changed.")
        case .needsNewerApp:
            String(localized: "This backup needs a newer Get a Grip. Update the app to import it.")
        case .couldNotSave: String(localized: "Couldn't save. Try again.")
        case .notEnoughSpace: String(localized: "Not enough free space.")
        case .iCloudNotFinished: String(localized: "iCloud is still downloading. Try again in a moment.")
        case .noSharedStorage: StorageMode.isolated.aboutLine
        }
    }
}
