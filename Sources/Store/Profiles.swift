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
    }

    nonisolated let id: ID
    let container: ModelContainer
    let personal: PersonalSettings
    let templates: TemplateStore

    private init(id: ID, container: ModelContainer, personal: PersonalSettings,
                 templates: TemplateStore) {
        self.id = id
        self.container = container
        self.personal = personal
        self.templates = templates
    }

    /// You: the database that syncs, the reminders, and every key and file the app used
    /// before there was anybody else.
    static func own(container: ModelContainer, storageMode: StorageMode,
                    clock: DayClock, settings: SettingsStore, personal: PersonalSettings,
                    reminders: ReminderPlanner,
                    unsavedSessions: UnsavedSessionDraftStore) -> Profile {
        Profile(id: .own, container: container, personal: personal,
                templates: TemplateStore(context: container.mainContext, clock: clock,
                                         settings: settings, personal: personal,
                                         storageMode: storageMode, reminders: reminders,
                                         unsavedSessions: unsavedSessions))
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

/// Everybody whose data is open, and whose is on screen.
///
/// **Yours stays open for the whole run**, whoever is on screen: iCloud imports into it,
/// and the reminders are planned from it. An extra that has been opened is kept as well —
/// releasing a container while a view or an undo still holds one of its rows is a crash.
@Observable @MainActor
final class Profiles {
    let own: Profile
    private(set) var active: Profile
    @ObservationIgnored private var opened: [Profile]

    init(own: Profile) {
        self.own = own
        active = own
        opened = [own]
    }

    func show(_ profile: Profile) {
        if !opened.contains(where: { $0 === profile }) { opened.append(profile) }
        if active !== profile { active = profile }
    }

    /// Back in the foreground: every open store, so nobody comes back to yesterday.
    func refreshIfDayChanged() {
        for profile in opened { profile.templates.refreshIfDayChanged() }
    }
}
