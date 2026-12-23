// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import CoreData
import SwiftData
import SwiftUI
import XCTest
@testable import Doigt

/// A person's data out to a file and into somebody's database, on real files throughout.
@MainActor
final class BackupTransferTests: XCTestCase {
    private var root: URL!
    private var suite = ""
    private var defaults: UserDefaults!
    private var clock: DayClock!
    private var settings: SettingsStore!
    private var reminders: ReminderRecorder!
    private var window: UIWindow?

    override func setUp() async throws {
        root = .temporaryDirectory.appending(path: "backup-\(UUID().uuidString)", directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        suite = "BackupTransferTests." + UUID().uuidString
        defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        clock = DayClock()
        settings = SettingsStore(defaults: defaults)
        settings.didAskNotificationPermission = true
        reminders = ReminderRecorder()
    }

    override func tearDown() async throws {
        window?.isHidden = true
        window = nil
        UserDefaults.standard.removePersistentDomain(forName: suite)
        try? FileManager.default.removeItem(at: root)
    }

    // MARK: - People and files

    /// You, on a file of your own. `cloud` never finds an account, which is what waits.
    private func you(_ name: String = "you", storageMode: StorageMode = .localOnly) throws -> Profile {
        let home = root.appending(path: name)
        return .own(container: try ProfileStorage.openExtra(in: home), storageMode: storageMode,
                    iCloud: ICloudArrival(defaults: defaults, findsNoAccount: { false }),
                    clock: clock, settings: settings, personal: PersonalSettings(file: home.appending(path: "personal.plist")),
                    reminders: reminders.planner,
                    unsavedSessions: UnsavedSessionDraftStore(directory: home.appending(path: "unsaved")))
    }

    private func somebody(_ name: String = "somebody") throws -> Profile {
        try .extra(UUID(), in: root.appending(path: name), clock: clock, settings: settings)
    }

    private func fill(_ profile: Profile, with rows: [BackupRow]) throws {
        let context = ModelContext(profile.container)
        for row in rows {
            switch row {
            case .routine(let row):
                let routine = SessionTemplate(row, sortIndex: row.sortIndex)
                routine.remindersEnabled = row.remindersEnabled
                context.insert(routine)
            case .workout(let row): context.insert(WorkoutLog(row))
            case .max(let row): context.insert(MaxRecord(row))
            case .criticalForce(let row): context.insert(CriticalForceRecord(row))
            }
        }
        try context.save()
    }

    private func file(_ rows: [BackupRow], header: BackupHeader = BackupHeader(exportedAt: .now)) throws -> URL {
        let url = root.appending(path: "\(UUID().uuidString).jsonl")
        let backup = BackupSample.file(rows, header: header)
        XCTAssertEqual(backup.leftOut, 0)
        try backup.data.write(to: url)
        return url
    }

    /// What is stored, as the lines a backup of it would hold after its first.
    private func contents(_ profile: Profile) async throws -> String {
        let export = try await BackupTransfer.export(profile.container, header: BackupHeader(exportedAt: .now), named: "contents.jsonl")
        XCTAssertEqual(export.leftOut, 0)
        let lines = try String(contentsOf: export.file, encoding: .utf8)
        return String(lines[(lines.firstIndex(of: "\n") ?? lines.startIndex)...])
    }

    @discardableResult
    private func bring(_ file: URL, into profile: Profile) async throws -> BackupTransfer.Outcome {
        let backup = BackupImport(file, into: profile, named: "Me")
        try await waitUntil { backup.step == .ready }
        backup.confirm()
        XCTAssertEqual(backup.step, .writing)
        try await waitUntil(timeout: .seconds(60)) { backup.step != .writing }
        guard case .done(let outcome) = backup.step else {
            XCTFail("\(backup.step) \(String(describing: backup.problem))")
            return .init()
        }
        return outcome
    }

    private func refusal(of file: URL, into profile: Profile) async throws -> BackupProblem? {
        let backup = BackupImport(file, into: profile, named: "Me")
        try await waitUntil { backup.step != .reading }
        guard case .refused(let problem) = backup.step else { return nil }
        return problem
    }

    // MARK: - Out

    func testAnExportIsTheFileBothAppsWrite() async throws {
        let profile = try you()
        try fill(profile, with: BackupSample.rows.reversed())
        let fixture = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("Fixtures/backup/sample.jsonl")
        let export = try await BackupTransfer.export(profile.container, header: BackupSample.header, named: "a.jsonl")
        XCTAssertEqual(export.file.lastPathComponent, "a.jsonl")
        XCTAssertEqual(export.leftOut, 0)
        // An empty name is the one column an import fills in.
        XCTAssertEqual(try Data(contentsOf: export.file),
                       Data(try String(contentsOf: fixture, encoding: .utf8)
                        .replacingOccurrences(of: #""name":"","#, with: #""name":"Daily no-hangs","#).utf8))
    }

    func testRowsThatCannotGoInAreCounted() async throws {
        let profile = try you()
        var early = BackupSample.climb
        early.startedAt = .distantPast
        try fill(profile, with: [.max(BackupSample.peak), .max(BackupSample.peak), .workout(early)])
        let export = try await BackupTransfer.export(profile.container, header: BackupSample.header, named: "a.jsonl")
        XCTAssertEqual(export.leftOut, 2, "a second copy, and a date no file may hold")
        let backup = try await BackupTransfer.check(export.file, for: profile.container)
        XCTAssertEqual(backup.counts, BackupCounts(maxes: 1))
    }

    /// Two copies of one routine, which iCloud can leave here, and only one of them edited.
    func testTheNewerCopyOfADoubledRoutineGoesOut() async throws {
        let profile = try you()
        var newer = BackupSample.routine
        newer.name = "Renamed"
        newer.updatedAt = newer.updatedAt.addingTimeInterval(60)
        try fill(profile, with: [.routine(BackupSample.routine)])
        try fill(profile, with: [.routine(newer)])
        let export = try await BackupTransfer.export(profile.container, header: BackupSample.header, named: "a.jsonl")
        let reader = try BackupReader(XCTUnwrap(InputStream(url: export.file)), now: .now)
        guard case .routine(let row)? = try reader.next() else { return XCTFail("no routine") }
        XCTAssertEqual(row.name, "Renamed")
    }

    /// It stays for as long as somebody may still be copying it, and not a moment longer.
    func testTheExportGoesOnceItHasBeenHandedOver() async throws {
        func share() async throws -> (URL, UIActivityViewController) {
            let export = try await BackupTransfer.export(you("sharing").container, header: BackupSample.header, named: "a.jsonl")
            var shared: URL? = export.file
            let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
            let window = UIWindow(windowScene: scene)
            self.window = window
            let host = UIHostingController(rootView: ShareSheet(file: Binding(get: { shared }, set: { shared = $0 })))
            window.rootViewController = host
            window.makeKeyAndVisible()
            var sheet: UIActivityViewController?
            try await waitUntil(timeout: .seconds(20)) {
                sheet = host.presentedViewController as? UIActivityViewController
                return sheet != nil
            }
            return (export.file, try XCTUnwrap(sheet))
        }
        let exists = { (file: URL) in FileManager.default.fileExists(atPath: file.path) }

        let (sent, sheet) = try await share()
        sheet.completionWithItemsHandler?(.airDrop, false, nil, nil)
        XCTAssertTrue(exists(sent), "backed out of one app, with the others still to choose from")
        sheet.completionWithItemsHandler?(.mail, true, nil, nil)
        XCTAssertFalse(exists(sent))

        let (kept, closed) = try await share()
        closed.completionWithItemsHandler?(nil, false, nil, nil)
        XCTAssertFalse(exists(kept), "closed without choosing anybody")
    }

    /// The app gone with its sheet still up, on the way out and on the way in.
    func testALaunchClearsWhatAKilledRunLeft() async throws {
        let profile = try you()
        let export = try await BackupTransfer.export(profile.container, header: BackupSample.header, named: "a.jsonl")
        _ = try await BackupTransfer.check(file(BackupSample.rows), for: profile.container)
        let incoming = URL.temporaryDirectory.appending(path: "backup-import")
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: incoming.path).count, 1)
        BackupTransfer.discardLeftovers()
        for url in [export.file, incoming] { XCTAssertFalse(FileManager.default.fileExists(atPath: url.path)) }
    }

    // MARK: - In

    func testABackupMovesEverythingAndASecondTimeNothing() async throws {
        let (from, to) = (try you(), try somebody())
        try fill(from, with: BackupSample.rows)
        let file = try file(BackupSample.rows, header: BackupHeader(exportedAt: .now, profileName: "Zoé", bodyMassKg: 68.45))

        let first = try await bring(file, into: to)
        XCTAssertEqual(first, .init(added: BackupCounts(routines: 2, workouts: 2, maxes: 2, criticalForces: 1), alreadyHere: 0,
                                    silenced: 1))
        // Both sides, with the one difference there is meant to be.
        for routine in try from.container.mainContext.fetch(FetchDescriptor<SessionTemplate>()) { routine.remindersEnabled = false }
        try from.container.mainContext.save()
        let after = try await contents(to)
        let original = try await contents(from)
        XCTAssertEqual(after, original)
        XCTAssertEqual(to.personal.bodyWeightKg, 68.45)

        to.personal.bodyWeightKg = 70
        let second = try await bring(file, into: to)
        XCTAssertEqual(second, .init(added: BackupCounts(), alreadyHere: 7))
        let again = try await contents(to)
        XCTAssertEqual(again, after)
        XCTAssertEqual(to.personal.bodyWeightKg, 70, "theirs stays")
    }

    func testAFileFromThisDeviceChangesNothing() async throws {
        let profile = try you()
        let store = profile.templates
        // Made by the app itself, so the dates carry more than milliseconds.
        var draft = RoutineDraft.starter
        draft.remindersEnabled = true
        draft.reminders = [ReminderTime(hour: 7, minute: 30)]
        XCTAssertNotNil(store.create(draft))
        XCTAssertNotNil(store.create(RoutineDraft.maxDay))
        XCTAssertNotNil(store.recordLoggedSession(.climbLimit, minutes: 90))
        XCTAssertNotNil(store.recordMax(31.5, for: GripSpec(), source: .measured, side: .left))
        profile.personal.bodyWeightKg = 70
        let before = try await contents(profile)
        let dates = try profile.container.mainContext.fetch(FetchDescriptor<SessionTemplate>()).map(\.updatedAt)

        let export = try await BackupTransfer.export(
            profile.container, header: BackupHeader(exportedAt: .now, bodyMassKg: 70), named: "a.jsonl")
        let outcome = try await bring(export.file, into: profile)
        XCTAssertEqual(outcome.added, BackupCounts())
        XCTAssertGreaterThanOrEqual(outcome.alreadyHere, 4)
        let after = try await contents(profile)
        XCTAssertEqual(after, before)
        let stored = try ModelContext(profile.container).fetch(FetchDescriptor<SessionTemplate>()).map(\.updatedAt)
        XCTAssertEqual(Set(stored), Set(dates), "not even a hair")
    }

    func testANewerRoutineWinsAndKeepsItsPlaceAndItsReminderSwitch() async throws {
        let profile = try you()
        var first = BackupSample.bareRoutine
        first.sortIndex = 0
        var ours = BackupSample.routine
        ours.sortIndex = 1
        ours.remindersEnabled = true
        try fill(profile, with: [.routine(first), .routine(ours)])
        profile.templates.syncDerived()
        // On screen, as a row the main context holds.
        let shown = try XCTUnwrap(profile.templates.routine(id: ours.id))
        XCTAssertEqual(shown.name, ours.name)

        var newer = ours
        newer.name = "Renamed elsewhere"
        newer.holdSeconds = 33
        newer.remindersData = Data("[600]".utf8)
        newer.remindersEnabled = false
        newer.sortIndex = 0
        newer.updatedAt = ours.updatedAt.addingTimeInterval(0.001)
        var older = first
        older.name = "Never"
        older.updatedAt = first.updatedAt.addingTimeInterval(-0.001)
        let outcome = try await bring(file([.routine(newer), .routine(older)]), into: profile)
        XCTAssertEqual(outcome, .init(added: BackupCounts(routines: 1), alreadyHere: 1))

        XCTAssertEqual(profile.templates.routineNames, [first.id: "Daily no-hangs", ours.id: "Renamed elsewhere"],
                       "what the screens read")
        XCTAssertEqual(shown.name, "Renamed elsewhere", "and the row they already hold")
        XCTAssertEqual(shown.holdSeconds, 33)
        XCTAssertEqual(shown.sortIndex, 1)
        XCTAssertTrue(shown.remindersEnabled)
        XCTAssertEqual(shown.reminders, [ReminderTime(hour: 10, minute: 0)])
        XCTAssertFalse(shown.hasChanges)
        try await waitUntil {
            self.reminders.plans.last?.first { $0.id == ours.id }?.reminders == [ReminderTime(hour: 10, minute: 0)]
        }
    }

    /// The same change made on two devices of one account, which iCloud can leave here twice.
    func testBothCopiesOfADoubledRoutineAreBroughtUpToDate() async throws {
        let profile = try you()
        var newer = BackupSample.routine
        newer.name = "Renamed elsewhere"
        newer.updatedAt = newer.updatedAt.addingTimeInterval(0.4)
        var half = BackupSample.routine
        half.updatedAt = newer.updatedAt
        half.name = "Already newer"
        try fill(profile, with: [.routine(BackupSample.routine), .routine(half)])
        let outcome = try await bring(file([.routine(newer)]), into: profile)
        XCTAssertEqual(outcome.added.routines, 1)
        let names = try ModelContext(profile.container).fetch(FetchDescriptor<SessionTemplate>()).map(\.name)
        XCTAssertEqual(names.sorted(), ["Already newer", "Renamed elsewhere"])
    }

    func testNewRoutinesComeLastInTheirOwnOrderWithRemindersOff() async throws {
        let profile = try you()
        XCTAssertNotNil(profile.templates.create(RoutineDraft.starter))
        let rows = (0..<4).map { index -> BackupRow in
            var row = BackupSample.routine
            row.id = BackupSample.id(100 + index)
            row.name = "R\(index)"
            row.sortIndex = 3 - index
            return .routine(row)
        }
        try await bring(file(rows), into: profile)
        let routines = try ModelContext(profile.container)
            .fetch(FetchDescriptor<SessionTemplate>(sortBy: [SortDescriptor(\.sortIndex)]))
        XCTAssertEqual(routines.map(\.name).dropFirst(), ["R3", "R2", "R1", "R0"])
        XCTAssertEqual(routines.map(\.sortIndex), [0, 1, 2, 3, 4])
        XCTAssertTrue(routines.dropFirst().allSatisfy { !$0.remindersEnabled && !$0.reminders.isEmpty })
    }

    /// Said once, for the routines that would have rung where they came from. One that is only
    /// brought up to date keeps the switch it has here.
    func testOnlyNewRoutinesThatHadRemindersAreSaidToBeSilent() async throws {
        func said(_ rows: [BackupRow], into profile: Profile) async throws -> Bool {
            let backup = BackupImport(try file(rows), into: profile, named: nil)
            try await waitUntil { backup.step == .ready }
            XCTAssertFalse(backup.hasSilencedReminders, "not before it is done")
            backup.confirm()
            try await waitUntil { if case .done = backup.step { true } else { false } }
            return backup.hasSilencedReminders
        }
        let profile = try you()
        var quiet = BackupSample.routine
        quiet.id = BackupSample.id(200)
        quiet.remindersEnabled = false
        let nothingRang = try await said([.routine(quiet), .workout(BackupSample.session)], into: profile)
        XCTAssertFalse(nothingRang)
        // The same routine again, newer, and on by now where it came from.
        var newer = quiet
        newer.remindersEnabled = true
        newer.updatedAt = quiet.updatedAt.addingTimeInterval(60)
        let updated = try await said([.routine(newer)], into: profile)
        XCTAssertFalse(updated, "it was here already")
        let new = try await said([.routine(newer), .routine(BackupSample.routine)], into: profile)
        XCTAssertTrue(new)
        let again = try await said([.routine(BackupSample.routine)], into: profile)
        XCTAssertFalse(again)
        // Nobody else has reminders to turn back on.
        let theirs = try await said([.routine(BackupSample.routine)], into: try somebody())
        XCTAssertFalse(theirs)
    }

    func testAnImportIntoSomebodyElseReachesNobodyElse() async throws {
        let (mine, theirs) = (try you(), try somebody())
        let routine = try XCTUnwrap(mine.templates.create(RoutineDraft.starter))
        // Your own plan arrives when it arrives, which on a busy machine is not at once.
        try await waitUntil { self.reminders.plans.last?.map(\.id) == [routine.id] }
        let before = try await contents(mine)
        try await bring(file(BackupSample.rows), into: theirs)
        let after = try await contents(mine)
        XCTAssertEqual(after, before)
        XCTAssertEqual(try ModelContext(theirs.container).fetchCount(FetchDescriptor<WorkoutLog>()), 2)
        XCTAssertFalse(try ModelContext(theirs.container).fetch(FetchDescriptor<SessionTemplate>()).contains(where: \.remindersEnabled))
        try await Task.sleep(for: .milliseconds(50))
        XCTAssertEqual(reminders.plans.last?.map(\.id), [routine.id])
        XCTAssertTrue(reminders.plans.flatMap { $0 }.allSatisfy { $0.id == routine.id }, "only yours are ever planned")
    }

    /// Rows that came in are rows like any other, and the same file has no say over what was
    /// done to them since.
    func testWhatCameInCanBeEditedMovedAndDeletedAndStaysSo() async throws {
        let profile = try you()
        let templates = profile.templates
        try fill(profile, with: [.routine(BackupSample.routine), .routine(BackupSample.bareRoutine)])
        templates.syncDerived()
        // Held by the main context from before the import, which then writes over it.
        let shown = try XCTUnwrap(templates.routine(id: BackupSample.routine.id))
        var newer = BackupSample.routine
        newer.name = "Renamed elsewhere"
        newer.updatedAt = newer.updatedAt.addingTimeInterval(60)
        let file = try file([.routine(newer), .workout(BackupSample.session)])
        try await bring(file, into: profile)

        var draft = shown.draft
        XCTAssertEqual(draft.plan.name, "Renamed elsewhere", "the editor opens on what came in")
        draft.plan.name = "Mine again"
        XCTAssertTrue(templates.update(shown, with: draft))
        templates.move(fromOffsets: [0], toOffset: 2)
        let order = templates.routine(id: shown.id)?.sortIndex
        let log = try XCTUnwrap(profile.container.mainContext.fetch(FetchDescriptor<WorkoutLog>()).first)
        XCTAssertTrue(templates.deleteSession(log))
        templates.undoDeleteSession()

        let outcome = try await bring(file, into: profile)
        XCTAssertEqual(outcome, .init(added: BackupCounts(), alreadyHere: 2))
        let stored = try ModelContext(profile.container).fetch(FetchDescriptor<SessionTemplate>())
        XCTAssertEqual(stored.count, 2)
        XCTAssertEqual(stored.first { $0.id == shown.id }?.name, "Mine again")
        XCTAssertEqual(stored.first { $0.id == shown.id }?.sortIndex, order)
        XCTAssertEqual(try ModelContext(profile.container).fetchCount(FetchDescriptor<WorkoutLog>()), 1)
    }

    func testAnUndoStillOnOfferEndsWithAnImport() async throws {
        let profile = try you()
        try fill(profile, with: BackupSample.rows)
        let context = profile.container.mainContext
        let file = try file(BackupSample.rows)
        XCTAssertTrue(profile.templates.deleteSession(try XCTUnwrap(context.fetch(FetchDescriptor<WorkoutLog>()).first)))
        XCTAssertTrue(profile.templates.delete(try XCTUnwrap(profile.templates.routine(id: BackupSample.routine.id))))
        try await bring(file, into: profile)
        XCTAssertNil(profile.templates.lastDeleted)
        XCTAssertNil(profile.templates.lastDeletedSession)
        profile.templates.undoDelete()
        profile.templates.undoDeleteSession()
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<SessionTemplate>()), 2)
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<WorkoutLog>()), 2)
    }

    // MARK: - Nothing changed

    func testWhatCannotBeReadIsRefusedAndNothingIsStored() async throws {
        let profile = try you()
        let whole = BackupSample.file(BackupSample.rows).data
        let cut = root.appending(path: "cut.jsonl")
        try whole.prefix(whole.count - 40).write(to: cut)
        let picture = root.appending(path: "picture.png")
        try Data((0..<9_000).map { UInt8(truncatingIfNeeded: $0 &* 31) }).write(to: picture)
        let huge = root.appending(path: "huge.jsonl")
        try Data().write(to: huge)
        try FileHandle(forWritingTo: huge).truncate(atOffset: UInt64(BackupFormat.maxFileBytes + 1))
        let header = BackupWriter(header: BackupHeader(exportedAt: .now)).firstLine
        let newer = root.appending(path: "newer.jsonl")
        try Data(String(decoding: header, as: UTF8.self).replacingOccurrences(of: #""version":1"#, with: #""version":2"#).utf8).write(to: newer)

        for file in [cut, picture, huge, root.appending(path: "gone.jsonl"), root!] {
            let problem = try await refusal(of: file, into: profile)
            XCTAssertEqual(problem, .couldNotRead, file.lastPathComponent)
        }
        let problem = try await refusal(of: newer, into: profile)
        XCTAssertEqual(problem, .needsNewerApp)
        XCTAssertEqual(try ModelContext(profile.container).fetchCount(FetchDescriptor<SessionTemplate>()), 0)
        let left = try FileManager.default.contentsOfDirectory(atPath: URL.temporaryDirectory.appending(path: "backup-import").path)
        XCTAssertTrue(left.isEmpty, "\(left)")
    }

    /// Our own copy, gone wrong between the two readings: rows went in, and none stay.
    func testAFailureHalfwayStoresNothing() async throws {
        let profile = try you()
        let backup = try await BackupTransfer.check(file(BackupSample.rows), for: profile.container)
        let folder = URL.temporaryDirectory.appending(path: "backup-import")
        let copy = folder.appending(path: try XCTUnwrap(FileManager.default.contentsOfDirectory(atPath: folder.path).first))
        let whole = try Data(contentsOf: copy)
        try whole.prefix(whole.count - 40).write(to: copy)
        do {
            _ = try await BackupTransfer.store(backup, in: profile.container)
            XCTFail("stored")
        } catch { XCTAssertEqual(BackupProblem(error), .couldNotRead) }
        for model in [BackupRow.Kind.routine, .workout] {
            let context = ModelContext(profile.container)
            XCTAssertEqual(model == .routine ? try context.fetchCount(FetchDescriptor<SessionTemplate>())
                                             : try context.fetchCount(FetchDescriptor<WorkoutLog>()), 0)
        }
    }

    /// A database that will not be written to. The file is still there to try again with.
    func testAFailedSaveSaysSoAndCanBeTriedAgain() async throws {
        let home = root.appending(path: "read-only")
        try fill(.own(container: try ProfileStorage.openExtra(in: home), storageMode: .localOnly,
                      iCloud: ICloudArrival(defaults: defaults), clock: clock, settings: settings,
                      personal: PersonalSettings(defaults: defaults), reminders: reminders.planner,
                      unsavedSessions: UnsavedSessionDraftStore(directory: home.appending(path: "unsaved"))),
                 with: [.max(BackupSample.peak)])
        let container = try ModelContainer(for: ProfileStorage.schema, configurations: [
            ModelConfiguration("Doigt", schema: ProfileStorage.schema, url: home.appending(path: "Doigt.store"),
                               allowsSave: false, cloudKitDatabase: .none)])
        let profile = Profile.own(container: container, storageMode: .localOnly, iCloud: ICloudArrival(defaults: defaults),
                                  clock: clock, settings: settings, personal: PersonalSettings(defaults: defaults),
                                  reminders: reminders.planner,
                                  unsavedSessions: UnsavedSessionDraftStore(directory: home.appending(path: "unsaved")))
        let header = BackupHeader(exportedAt: .now, bodyMassKg: 68)
        let backup = BackupImport(try file(BackupSample.rows, header: header), into: profile, named: "Me")
        try await waitUntil { backup.step == .ready }
        for _ in 0..<2 {
            backup.confirm()
            try await waitUntil { backup.step == .ready }
            XCTAssertEqual(backup.problem, .couldNotSave)
        }
        XCTAssertNil(profile.personal.bodyWeightKg)
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<MaxRecord>()), 1)
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<WorkoutLog>()), 0)
    }

    /// Before anything is written: a database that has filled the device does not open again.
    func testWithoutRoomForItNothingIsWritten() async throws {
        let profile = try you()
        let file = try file(BackupSample.rows)
        let size = Int64(try XCTUnwrap(file.resourceValues(forKeys: [.fileSizeKey]).fileSize))
        func problem(_ free: Int64?) async throws -> BackupProblem? {
            let backup = try await BackupTransfer.check(file, for: profile.container)
            do {
                _ = try await BackupTransfer.store(backup, in: profile.container, freeSpace: { _ in free })
                return nil
            } catch { return BackupProblem(error) }
        }
        for free in [0, 3 * size - 1] {
            let refused = try await problem(free)
            XCTAssertEqual(refused, .notEnoughSpace)
            XCTAssertEqual(try ModelContext(profile.container).fetchCount(FetchDescriptor<WorkoutLog>()), 0)
        }
        XCTAssertEqual(BackupProblem.notEnoughSpace.message, "Not enough free space.")
        for free in [3 * size, nil] {
            let stored = try await problem(free)
            XCTAssertNil(stored)
        }
        XCTAssertEqual(try ModelContext(profile.container).fetchCount(FetchDescriptor<WorkoutLog>()), 2)
        XCTAssertNotNil(BackupTransfer.freeSpace(at: file))
        // Copying the picked file can be what fills it.
        XCTAssertEqual(BackupProblem(CocoaError(.fileWriteOutOfSpace)), .notEnoughSpace)
    }

    // MARK: - Said before the confirm

    func testRoutinesTheFileHasANewerVersionOfAreCounted() async throws {
        let (mine, theirs) = (try you(), try somebody())
        let ours = BackupSample.routine
        try fill(mine, with: [.routine(ours), .routine(BackupSample.bareRoutine)])
        var (newer, older, new) = (ours, BackupSample.bareRoutine, ours)
        newer.updatedAt = newer.updatedAt.addingTimeInterval(1)
        older.updatedAt = older.updatedAt.addingTimeInterval(-1)
        new.id = BackupSample.id(300)
        let file = try file([.routine(newer), .routine(older), .routine(new), .max(BackupSample.peak)])
        let updates = try await BackupTransfer.check(file, for: mine.container).updates
        XCTAssertEqual(updates, 1)
        let nobodys = try await BackupTransfer.check(file, for: theirs.container).updates
        XCTAssertEqual(nobodys, 0, "nothing of theirs is replaced")
        try await bring(file, into: mine)
        let again = try await BackupTransfer.check(file, for: mine.container).updates
        XCTAssertEqual(again, 0)
    }

    func testFieldsOfANewerAppAreCounted() async throws {
        let profile = try you()
        let file = try file(BackupSample.rows)
        let known = try await BackupTransfer.check(file, for: profile.container).skippedFields
        XCTAssertEqual(known, 0)
        let text = try String(contentsOf: file, encoding: .utf8)
        try text.replacingOccurrences(of: #""type":"max""#, with: #""type":"max","wobble":1"#)
            .write(to: file, atomically: true, encoding: .utf8)
        let checked = try await BackupTransfer.check(file, for: profile.container)
        XCTAssertEqual(checked.skippedFields, 2)
        XCTAssertEqual(checked.skipped, 0, "the rows themselves come in")
    }

    /// Yours, in a database that syncs, with somebody signed in: only then do the other
    /// devices get it by themselves.
    func testOnlyWhatICloudTakesOnIsSaidToReachTheOtherDevices() async throws {
        func isSynced(_ profile: Profile) async throws -> Bool {
            let backup = BackupImport(try file(BackupSample.rows), into: profile, named: nil)
            try await waitUntil { backup.step == .ready }
            try await Task.sleep(for: .milliseconds(100))
            backup.close()
            return backup.isSynced
        }
        let cloud = try await isSynced(you(storageMode: .cloud))
        XCTAssertTrue(cloud)
        for profile in [try you("local"), try somebody()] {
            let synced = try await isSynced(profile)
            XCTAssertFalse(synced)
        }
        let signedOut = await ICloudArrival(defaults: defaults, findsNoAccount: { true }).takesOn(from: .cloud)
        XCTAssertFalse(signedOut)
    }

    // MARK: - iCloud

    /// Half a history is as wrong on the way out as on the way in. And nobody else comes on
    /// screen while it is made, or the finished file would have no sheet to go to.
    func testAnExportWaitsForICloudAndHoldsEverybodyElseBack() async throws {
        let own = try you(storageMode: .cloud)
        try fill(own, with: BackupSample.rows)
        let profiles = Profiles(own: own, folders: ProfileFolders(root: root.appending(path: "Profiles")),
                                clock: clock, settings: settings)
        profiles.add("Alex")
        let alex = profiles.active.id
        profiles.deleteActive()
        do {
            _ = try await profiles.exportBackup(within: .milliseconds(200))
            XCTFail("exported")
        } catch { XCTAssertEqual(BackupProblem(error), .iCloudNotFinished) }
        XCTAssertFalse(profiles.isExporting)

        let export = Task { try await profiles.exportBackup() }
        try await waitUntil { profiles.isExporting }
        profiles.undoDelete()
        XCTAssertEqual(profiles.active.id, .own)
        XCTAssertEqual(profiles.lastDeleted?.id, alex, "still on offer")
        profiles.add("Mia")
        XCTAssertEqual(profiles.active.id, .own)
        try post(.import, finished: true, succeeded: true)
        let file = try await export.value.file
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))

        profiles.undoDelete()
        XCTAssertEqual(profiles.active.id, alex)
        // Theirs has nothing to wait for, and what is made of it goes with them.
        let theirs = try await profiles.exportBackup(within: .zero).file
        profiles.deleteActive()
        XCTAssertFalse(FileManager.default.fileExists(atPath: theirs.path))
    }

    func testYoursWaitsForICloudAndStoresNothingIfItNeverComes() async throws {
        let profile = try you(storageMode: .cloud)
        let backup = BackupImport(try file(BackupSample.rows), into: profile, named: "Me", limit: .milliseconds(300))
        try await waitUntil { backup.step == .ready }
        backup.confirm()
        XCTAssertEqual(backup.step, .waiting)
        try await waitUntil { backup.step == .ready }
        XCTAssertEqual(backup.problem, .iCloudNotFinished)
        XCTAssertEqual(try ModelContext(profile.container).fetchCount(FetchDescriptor<WorkoutLog>()), 0)

        // It comes, and the same sheet goes on.
        backup.confirm()
        XCTAssertNil(backup.problem)
        try post(.import, finished: true, succeeded: true)
        try await waitUntil { if case .done = backup.step { true } else { false } }
        XCTAssertEqual(try ModelContext(profile.container).fetchCount(FetchDescriptor<WorkoutLog>()), 2)
        // Remembered: the next launch does not wait.
        XCTAssertTrue(ICloudArrival(defaults: defaults).isSettled(for: .cloud))
    }

    func testCancellingTheWaitStoresNothingEvenIfICloudThenComes() async throws {
        let profile = try you(storageMode: .cloud)
        let backup = BackupImport(try file(BackupSample.rows), into: profile, named: "Me")
        try await waitUntil { backup.step == .ready }
        backup.confirm()
        try await Task.sleep(for: .milliseconds(150))
        backup.close()
        try post(.import, finished: true, succeeded: true)
        try await Task.sleep(for: .milliseconds(400))
        XCTAssertEqual(backup.step, .waiting)
        XCTAssertEqual(try ModelContext(profile.container).fetchCount(FetchDescriptor<WorkoutLog>()), 0)
    }

    func testOnlyAFinishedImportThatSucceededIsAnArrival() async throws {
        let iCloud = ICloudArrival(defaults: defaults, findsNoAccount: { false })
        XCTAssertFalse(iCloud.isSettled(for: .cloud))
        for mode in [StorageMode.localOnly, .isolated, .deviceOnly] { XCTAssertTrue(iCloud.isSettled(for: mode)) }
        try post(.setup, finished: true, succeeded: true)
        try post(.export, finished: true, succeeded: true)
        try post(.import, finished: false, succeeded: false)
        try post(.import, finished: true, succeeded: false)
        try await Task.sleep(for: .milliseconds(100))
        XCTAssertFalse(iCloud.hasArrived)
        XCTAssertFalse(ICloudArrival(defaults: defaults).hasArrived)
        try post(.import, finished: true, succeeded: true)
        try await waitUntil { iCloud.hasArrived }
    }

    /// Whatever a gauge may report, a backup takes: one wild reading must not cost the session.
    func testABackupTakesEveryReadingAGaugeMayGive() {
        XCTAssertEqual(BackupFormat.maxKg, DeviceStore.maxAcceptedKilograms)
    }

    func testNobodySignedInMeansNothingToWaitFor() async throws {
        let iCloud = ICloudArrival(defaults: defaults, findsNoAccount: { true })
        let settled = await iCloud.arrives(within: .seconds(5))
        XCTAssertTrue(settled)
        XCTAssertFalse(ICloudArrival(defaults: defaults).hasArrived, "signing in later brings something")
        // An answer that never comes does not hold the wait open.
        let slow = ICloudArrival(defaults: defaults, findsNoAccount: { try? await Task.sleep(for: .seconds(60)); return true })
        let start = ContinuousClock.now
        let arrived = await slow.arrives(within: .milliseconds(200))
        XCTAssertFalse(arrived)
        XCTAssertLessThan(ContinuousClock.now - start, .seconds(20))
    }

    func testAnotherProfileNeverWaits() async throws {
        let theirs = try somebody()
        XCTAssertNil(theirs.iCloud)
        XCTAssertEqual(theirs.templates.storageMode, .deviceOnly)
        try await bring(file(BackupSample.rows), into: theirs)
    }

    /// The system's own event object, which only the system can make: filled in by key.
    private func post(_ type: NSPersistentCloudKitContainer.EventType, finished: Bool, succeeded: Bool) throws {
        let event = try XCTUnwrap(class_createInstance(NSPersistentCloudKitContainer.Event.self, 0) as? NSObject)
        event.setValue(type.rawValue, forKey: "type")
        event.setValue(succeeded, forKey: "succeeded")
        event.setValue(Date.now, forKey: "startDate")
        if finished { event.setValue(Date.now, forKey: "endDate") }
        NotificationCenter.default.post(name: NSPersistentCloudKitContainer.eventChangedNotification, object: nil,
                                        userInfo: [NSPersistentCloudKitContainer.eventNotificationUserInfoKey: event])
    }

    // MARK: - A long history

    /// `count` sessions of `pulls` pulls each, two a day into the past.
    private func history(_ count: Int, pulls: Int) -> [BackupRow] {
        let plan = RoutineDraft.starter.normalized.plan.executable
        let slots = PlanMath.sequence(for: plan).prefix(pulls)
        let planData = BlobCodec.encode(plan)!
        return (0..<count).map { index in
            let day = DayStamp.today() - index / 2
            let started = day.date().addingTimeInterval(index.isMultiple(of: 2) ? 19 * 3600 : 8 * 3600)
            let pulls = slots.enumerated().map { at, slot in
                var pull = RepSummary(setIndex: slot.setIndex, repIndex: slot.repIndex, side: slot.side, grip: slot.grip,
                                      targetSeconds: slot.holdSeconds, heldSeconds: Double(slot.holdSeconds) + 0.0123,
                                      peakKg: 21.37 + Double(index % 40) / 7, avgKg: 19.11 + Double(at) / 13, outcome: .completed)
                pull.startedElapsedSeconds = Double(at) * 31.007
                pull.endedElapsedSeconds = Double(at) * 31.007 + 10.0123
                return pull
            }
            var row = BackupSample.session
            row.id = UUID()
            row.startedAt = started
            row.finishedAt = started.addingTimeInterval(1260)
            row.dayKey = day.raw
            row.planData = planData
            row.resultsData = BlobCodec.encode(pulls)!
            return .workout(row)
        }
    }

    /// Longest time the main thread was busy, asked every few milliseconds.
    private final class Heartbeat {
        private(set) var longest: Duration = .zero
        private var task: Task<Void, Never>?
        @MainActor func start() {
            task = Task { @MainActor [weak self] in
                var last = ContinuousClock.now
                while !Task.isCancelled {
                    try? await Task.sleep(for: .milliseconds(2))
                    let now = ContinuousClock.now
                    self?.longest = max(self?.longest ?? .zero, now - last)
                    last = now
                }
            }
        }
        func stop() { task?.cancel() }
    }

    func testFourThousandWorkoutsLeaveTheMainThreadFree() async throws {
        let profile = try you()
        let picked = try file(history(4_000, pulls: 6))
        let size = try XCTUnwrap(picked.resourceValues(forKeys: [.fileSizeKey]).fileSize)
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        self.window = window
        window.rootViewController = UIHostingController(rootView: Color.clear.world(of: profile)
            .environment(clock).environment(settings).environment(DeviceStore()))
        window.makeKeyAndVisible()
        try await Task.sleep(for: .milliseconds(500))

        let heart = Heartbeat()
        heart.start()
        let start = ContinuousClock.now
        let backup = BackupImport(picked, into: profile, named: "Me")
        try await waitUntil(timeout: .seconds(60)) { backup.step == .ready }
        let checked = ContinuousClock.now
        backup.confirm()
        try await waitUntil(timeout: .seconds(120)) { backup.step != .writing }
        let stored = ContinuousClock.now
        heart.stop()
        XCTAssertEqual(backup.step, .done(.init(added: BackupCounts(workouts: 4_000), alreadyHere: 0)))
        print("Backup timing: \(size / 1024) KB, check \(checked - start), store \(stored - checked), "
              + "longest stop of the main thread \(heart.longest)")
        // It takes a tenth of that, and the import itself several times it: enough room for a
        // machine that is busy with something else.
        XCTAssertLessThan(heart.longest, .seconds(1))
    }

    /// As many as a file may bring. Built all at once they held Today for nineteen seconds,
    /// and for two more at every session saved.
    func testTwoHundredRoutinesDoNotHoldTodayUp() async throws {
        let own = try you()
        try fill(own, with: (0..<200).map {
            var row = BackupSample.routine
            row.id = UUID()
            row.name = "R\($0)"
            row.sortIndex = $0
            return .routine(row)
        })
        own.templates.syncDerived()
        let profiles = Profiles(own: own, folders: ProfileFolders(root: root.appending(path: "Profiles")),
                                clock: clock, settings: settings)
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        // The phone's deck, then the two columns of a wide window.
        for (isWide, size) in [(false, scene.screen.bounds.size), (true, CGSize(width: 834, height: 1194))] {
            let window = UIWindow(windowScene: scene)
            window.frame.size = size
            self.window?.isHidden = true
            self.window = window
            let host = UIHostingController(rootView: AppRootView().environment(ReminderTaps())
                .environment(profiles).environment(clock).environment(settings).environment(DeviceStore()))
            host.traitOverrides.horizontalSizeClass = isWide ? .regular : .compact
            window.rootViewController = host
            func longestStop(_ work: () -> Void) async throws -> Duration {
                let heart = Heartbeat()
                heart.start()
                try await Task.sleep(for: .milliseconds(20))
                work()
                try await Task.sleep(for: .seconds(1))
                heart.stop()
                return heart.longest
            }
            let shown = try await longestStop { window.makeKeyAndVisible() }
            let saved = try await longestStop { _ = own.templates.recordLoggedSession(.hangManual) }
            print("MEASURE 200 routines, wide \(isWide): shown \(shown), saved \(saved)")
            // Under what it was, with room for a machine several times slower.
            XCTAssertLessThan(shown, .seconds(15))
            XCTAssertLessThan(saved, .seconds(1.5))
        }
    }
}
