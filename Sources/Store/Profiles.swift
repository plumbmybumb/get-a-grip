// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation
import Observation
import SwiftData

/// One person's whole world: their database, the store over it, and the settings that are
/// theirs rather than the device's. One database each, so nobody's session can land in
/// somebody else's history.
@MainActor
final class Profile: Identifiable {
    enum ID: Hashable, Sendable {
        case own
        case extra(UUID)

        var extra: UUID? {
            if case .extra(let id) = self { id } else { nil }
        }
    }

    nonisolated let id: ID
    let container: ModelContainer
    let personal: PersonalSettings
    let templates: TemplateStore
    /// Yours alone syncs, so an import into anybody else has nothing to wait for.
    let iCloud: ICloudArrival?
    /// While iCloud has yet to bring what is yours. A backup compared with the part that is
    /// here, or made of it, would be wrong and look right.
    var pendingICloud: ICloudArrival? {
        iCloud.flatMap { $0.isSettled(for: templates.storageMode) ? nil : $0 }
    }

    private init(id: ID, container: ModelContainer, personal: PersonalSettings,
                 templates: TemplateStore, iCloud: ICloudArrival? = nil) {
        self.id = id
        self.container = container
        self.personal = personal
        self.templates = templates
        self.iCloud = iCloud
    }

    /// You: the database that syncs, the reminders, and every key and file the app used
    /// before there was anybody else.
    static func own(container: ModelContainer, storageMode: StorageMode, iCloud: ICloudArrival,
                    clock: DayClock, settings: SettingsStore, personal: PersonalSettings,
                    reminders: ReminderPlanner,
                    unsavedSessions: UnsavedSessionDraftStore) -> Profile {
        Profile(id: .own, container: container, personal: personal,
                templates: TemplateStore(context: container.mainContext, clock: clock,
                                         settings: settings, personal: personal,
                                         storageMode: storageMode, reminders: reminders,
                                         unsavedSessions: unsavedSessions),
                iCloud: iCloud)
    }

    /// Somebody else, wholly inside `folder`. There is no planner to pass: only your
    /// store may schedule, because a plan replaces every reminder the app owns.
    static func extra(_ id: UUID, in folder: URL,
                      clock: DayClock, settings: SettingsStore) throws -> Profile {
        let container = try ProfileStorage.openExtra(in: folder)
        let personal = PersonalSettings(file: folder.appending(path: "personal.plist"))
        let unsaved = UnsavedSessionDraftStore(
            directory: folder.appending(path: "unsaved-sessions", directoryHint: .isDirectory))
        return Profile(id: .extra(id), container: container, personal: personal,
                       templates: TemplateStore(context: container.mainContext, clock: clock,
                                                settings: settings, personal: personal,
                                                storageMode: .deviceOnly, reminders: nil,
                                                unsavedSessions: unsaved))
    }
}

/// Who trains on this device, and whose training is on screen.
///
/// **Yours stays open for the whole run**, whoever is on screen: iCloud imports into it,
/// and the reminders are planned from it. An extra that has been opened is kept as well —
/// releasing a container while a view or an undo still holds one of its rows is a crash.
@Observable @MainActor
final class Profiles {
    struct Person: Identifiable, Equatable {
        let id: Profile.ID
        /// What they were called; nil for you until you rename yourself.
        var givenName: String?

        var name: String {
            givenName ?? (id == .own ? String(localized: "Me") : String(localized: "Profile"))
        }
    }

    let own: Profile
    private(set) var active: Profile
    /// You first, then everybody else in the order they were added.
    private(set) var people: [Person]

    @ObservationIgnored private var opened: [Profile.ID: Profile]
    @ObservationIgnored private let folders: ProfileFolders
    @ObservationIgnored private let clock: DayClock
    @ObservationIgnored private let settings: SettingsStore
    @ObservationIgnored private let undoWindow: Duration

    /// Whoever was deleted in the last run goes first, then whoever was on screen last
    /// comes back. Somebody who cannot be opened leaves YOU on screen and stays the one to
    /// open on, so the next launch tries them again.
    init(own: Profile, folders: ProfileFolders, clock: DayClock, settings: SettingsStore,
         undoWindow: Duration = TemplateStore.undoWindow) {
        self.own = own
        self.folders = folders
        self.clock = clock
        self.settings = settings
        self.undoWindow = undoWindow
        active = own
        opened = [.own: own]
        folders.finishDeleting()
        people = Self.people(in: folders)
        if let last = folders.notes().lastShown, person(.extra(last)) != nil { bring(.extra(last)) }
    }

    private static func people(in folders: ProfileFolders) -> [Person] {
        [Person(id: .own, givenName: folders.notes().ownName)]
            + folders.everybody().filter { !$0.card.isDeleted }
                .map { Person(id: .extra($0.id), givenName: $0.card.name) }
    }

    func person(_ id: Profile.ID) -> Person? { people.first { $0.id == id } }

    /// Whose training is on screen, while it is not yours.
    var extraName: String? { active.id == .own ? nil : person(active.id)?.name }

    /// Back in the foreground: every open store, so nobody comes back to yesterday.
    func refreshIfDayChanged() {
        for profile in opened.values { profile.templates.refreshIfDayChanged() }
    }

    // MARK: - What the root asks and says
    //
    // Above the tabs, because a change of person rebuilds everything below: a dialog
    // presented from Today would be torn down by the very answer it was given.

    enum Naming: Equatable { case add, rename }
    enum Problem: Equatable { case couldNotOpen, couldNotSave }

    var naming: Naming?
    var problem: Problem?

    // MARK: - Who is on screen

    /// False when they could not be opened, or a backup is being written; whoever was on
    /// screen still is.
    @discardableResult
    func show(_ id: Profile.ID) -> Bool {
        guard !isExporting, bring(id) else { return false }
        var notes = folders.notes()
        notes.lastShown = id.extra
        // A write that fails costs the next launch one tap, nothing else.
        try? folders.write(notes)
        return true
    }

    #if DEBUG
    /// Called with whoever is about to leave the screen — see `DebugProfiles.saveOnSwitch`.
    @ObservationIgnored var willChange: ((Profile) -> Void)?
    #endif

    @discardableResult
    private func bring(_ id: Profile.ID) -> Bool {
        do {
            let profile = try profile(id)
            guard active !== profile else { return true }
            #if DEBUG
            willChange?(active)
            #endif
            active = profile
            return true
        } catch {
            problem = .couldNotOpen
            return false
        }
    }

    private func profile(_ id: Profile.ID) throws -> Profile {
        if let open = opened[id] { return open }
        guard let extra = id.extra else { return own }
        let profile = try Profile.extra(extra, in: folders.folder(of: extra), clock: clock, settings: settings)
        opened[id] = profile
        return profile
    }

    // MARK: - A backup

    /// It is being written, with the share sheet still to come. Nothing may take the screen it
    /// belongs to away, so nobody else comes on screen until then.
    private(set) var isExporting = false

    /// Of whoever is on screen.
    func exportBackup(within limit: Duration = ICloudArrival.limit) async throws -> BackupTransfer.Export {
        let (profile, extraName) = (active, extraName)
        guard profile.templates.storageMode != .isolated else { throw BackupProblem.noSharedStorage }
        isExporting = true
        defer { isExporting = false }
        if let pending = profile.pendingICloud, !(await pending.arrives(within: limit)) {
            throw BackupProblem.iCloudNotFinished
        }
        let header = BackupHeader(exportedAt: .now, profileName: person(profile.id)?.givenName,
                                  bodyMassKg: profile.personal.bodyWeightKg)
        // The day it is here; the style's own default is Greenwich's.
        let day = header.exportedAt.formatted(Date.ISO8601FormatStyle(timeZone: .current).year().month().day())
        let name = ExportFileName.name("get-a-grip-backup-\(day).\(BackupFormat.fileExtension)", for: extraName)
        return try await BackupTransfer.export(profile.container, header: header, named: name)
    }

    // MARK: - Names

    /// Kept, and on screen at once.
    func add(_ name: String) {
        do {
            let id = try folders.add(name: RoutineShare.sanitizedName(name))
            people = Self.people(in: folders)
            show(.extra(id))
        } catch {
            problem = .couldNotSave
        }
    }

    /// Whoever is on screen.
    func rename(_ name: String) {
        let name = RoutineShare.sanitizedName(name)
        do {
            if let id = active.id.extra {
                var card = folders.card(of: id)
                card.name = name
                try folders.write(card, of: id)
            } else {
                var notes = folders.notes()
                notes.ownName = name
                try folders.write(notes)
            }
            people = Self.people(in: folders)
        } catch {
            problem = .couldNotSave
        }
    }

    // MARK: - Starting from somebody else's routines

    struct RoutineSource {
        let person: Person
        let routines: [RoutineDraft]
    }

    /// Somebody besides whoever is on screen.
    var hasOthers: Bool { people.contains { $0.id != active.id } }

    /// Everybody else's routines, for whoever is on screen to copy. It opens everybody, so
    /// only a tap asks. Somebody with none is left out, and so is somebody who cannot be
    /// opened: nobody asked for them.
    func routinesToCopy() -> [RoutineSource] {
        people.filter { $0.id != active.id }.compactMap { person in
            let routines = (try? profile(person.id))?.templates.routineDrafts() ?? []
            return routines.isEmpty ? nil : RoutineSource(person: person, routines: routines)
        }
    }

    // MARK: - Deleting somebody
    //
    // The mark is what deletes. Killed before it is written, nothing has happened; killed
    // after it, the offer to undo is gone and the next launch does the rest. Never sooner,
    // because an open database is not released while the app runs.

    /// Who the Undo bar offers to bring back.
    private(set) var lastDeleted: Person?
    @ObservationIgnored private var undoExpiry: Task<Void, Never>?

    /// Whoever is on screen, unless that is you: yours has nothing to mark.
    func deleteActive() {
        guard !isExporting, let id = active.id.extra, let person = person(active.id) else { return }
        guard mark(id, deleted: true) else { return }
        BackupTransfer.discardExport()
        show(.own)
        lastDeleted = person
        undoExpiry?.cancel()
        undoExpiry = Task { [weak self, undoWindow] in
            try? await Task.sleep(for: undoWindow)
            guard !Task.isCancelled else { return }
            self?.lastDeleted = nil
        }
    }

    /// Back as they were, on screen included.
    func undoDelete() {
        guard !isExporting, let person = lastDeleted, let id = person.id.extra,
              mark(id, deleted: false) else { return }
        undoExpiry?.cancel()
        lastDeleted = nil
        show(person.id)
    }

    private func mark(_ id: UUID, deleted: Bool) -> Bool {
        var card = folders.card(of: id)
        card.isDeleted = deleted
        do {
            try folders.write(card, of: id)
            people = Self.people(in: folders)
            return true
        } catch {
            problem = .couldNotSave
            return false
        }
    }
}
