// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import SwiftUI
import XCTest
@testable import Doigt

/// More than one person on one phone: nothing of an extra profile's may reach iCloud, your
/// reminders, your settings or your database, and nothing of yours may have moved.
@MainActor
final class ProfileStorageTests: XCTestCase {
    private var folders: [URL] = []

    override func tearDown() async throws {
        for folder in folders { try? FileManager.default.removeItem(at: folder) }
        folders = []
    }

    private func folder() -> URL {
        let url = URL.temporaryDirectory.appending(path: "profile-\(UUID().uuidString)",
                                                   directoryHint: .isDirectory)
        folders.append(url)
        return url
    }

    private func suite() throws -> UserDefaults {
        let name = "ProfileStorageTests." + UUID().uuidString
        addTeardownBlock { UserDefaults.standard.removePersistentDomain(forName: name) }
        return try XCTUnwrap(UserDefaults(suiteName: name))
    }

    /// It is in the backups of the phone, so "on this device only" was not true.
    func testAnExtraProfileIsSaidToBeInTheDevicesBackups() {
        XCTAssertEqual(StorageMode.deviceOnly.aboutLine, "Stored on this device and in its backups.")
    }

    private struct World {
        let clock: DayClock
        let settings: SettingsStore
        let reminders: ReminderRecorder
        let own: Profile
        let extra: Profile
        let extraFolder: URL
    }

    /// You and one extra, each on a real file. The extra is opened exactly as the app
    /// opens one; yours stands on a temporary file instead of the App Group's.
    private func makeWorld() throws -> World {
        let defaults = try suite()
        let clock = DayClock()
        let settings = SettingsStore(defaults: defaults)
        let reminders = ReminderRecorder()
        let home = folder()
        let own = Profile.own(
            container: try ProfileStorage.openExtra(in: home), storageMode: .localOnly,
            iCloud: ICloudArrival(defaults: defaults), clock: clock, settings: settings, personal: PersonalSettings(defaults: defaults),
            reminders: reminders.planner,
            unsavedSessions: UnsavedSessionDraftStore(directory: home.appending(path: "unsaved")))
        let extraFolder = folder()
        return World(clock: clock, settings: settings, reminders: reminders, own: own,
                     extra: try .extra(UUID(), in: extraFolder, clock: clock, settings: settings),
                     extraFolder: extraFolder)
    }

    /// A routine with its reminders ON and a time set: what your store would plan from.
    private func reminding(_ name: String) -> RoutineDraft {
        var draft = RoutineDraft.starter
        draft.plan.name = name
        draft.remindersEnabled = true
        draft.reminders = [ReminderTime(hour: 7, minute: 30)]
        return draft
    }

    /// You and one extra as the app holds them, with you on screen.
    private func people(in w: World) -> (profiles: Profiles, extra: Profile) {
        let profiles = Profiles(own: w.own, folders: ProfileFolders(root: folder()),
                                clock: w.clock, settings: w.settings)
        profiles.add("Alex")
        let extra = profiles.active
        profiles.show(.own)
        return (profiles, extra)
    }

    private func names(in container: ModelContainer) throws -> [String] {
        try ModelContext(container)
            .fetch(FetchDescriptor<SessionTemplate>(sortBy: [SortDescriptor(\.name)])).map(\.name)
    }

    // MARK: - No iCloud

    func testAnExtraProfilesStoreIsOpenedWithoutICloud() throws {
        let folder = folder()
        let config = ProfileStorage.extraConfiguration(in: folder)
        XCTAssertNil(config.cloudKitContainerIdentifier)
        // The identifier alone proves nothing here: a simulator build has no iCloud
        // entitlement, so `.automatic` finds no container either. The setting is the fact.
        XCTAssertEqual(String(describing: config.cloudKitDatabase),
                       String(describing: ModelConfiguration.CloudKitDatabase.none))
        XCTAssertNotEqual(String(describing: config.cloudKitDatabase),
                          String(describing: ModelConfiguration.CloudKitDatabase.automatic),
                          "if these ever print alike, this test has stopped testing")
        XCTAssertEqual(config.url, folder.appending(path: "Doigt.store"))

        let opened = try XCTUnwrap(try ProfileStorage.openExtra(in: folder).configurations.first)
        XCTAssertNil(opened.cloudKitContainerIdentifier)
        XCTAssertEqual(String(describing: opened.cloudKitDatabase),
                       String(describing: ModelConfiguration.CloudKitDatabase.none))
    }

    // MARK: - Two databases, open together

    /// The ground the whole feature stands on: the same model types in two open
    /// containers, saved turn and turn about, and read back from the files.
    func testTwoOpenDatabasesWithInterleavedSavesStaySeparate() throws {
        let homes = [folder(), folder()]
        let containers = try homes.map { try ProfileStorage.openExtra(in: $0) }
        for round in 0..<20 {
            for (side, container) in containers.enumerated() {
                let context = container.mainContext
                context.insert(SessionTemplate(draft: reminding("\(side)-\(round)"), sortIndex: round))
                // The other one is left DIRTY across this save. Its row carries the number
                // of the database it is put INTO, which is what is read back below.
                let other = 1 - side
                containers[other].mainContext.insert(
                    WorkoutLog(logged: .hangManual, day: .today(), at: .now, sessionsPerDayTarget: other + 1))
                try context.save()
            }
        }
        try containers.forEach { try $0.mainContext.save() }

        for (side, home) in homes.enumerated() {
            let reopened = ModelContext(try ProfileStorage.openExtra(in: home))
            let routines = try reopened.fetch(FetchDescriptor<SessionTemplate>())
            XCTAssertEqual(Set(routines.map(\.name)), Set((0..<20).map { "\(side)-\($0)" }))
            let logs = try reopened.fetch(FetchDescriptor<WorkoutLog>())
            XCTAssertEqual(logs.count, 20)
            XCTAssertEqual(Set(logs.map(\.sessionsPerDayTarget)), [side + 1])
        }
    }

    func testTwoStoresNeverSeeEachOthersRows() throws {
        let w = try makeWorld()
        for round in 0..<5 {
            XCTAssertNotNil(w.own.templates.create(reminding("mine \(round)")))
            XCTAssertNotNil(w.extra.templates.create(reminding("theirs \(round)")))
            XCTAssertNotNil(w.extra.templates.recordLoggedSession(.hangManual))
        }
        w.own.templates.recordMax(40, for: GripSpec())
        w.extra.templates.recordMax(25, for: GripSpec())

        XCTAssertEqual(try names(in: w.own.container), (0..<5).map { "mine \($0)" })
        XCTAssertEqual(try names(in: w.extra.container), (0..<5).map { "theirs \($0)" })
        XCTAssertEqual(w.own.templates.unattributedHangsToday, 0)
        XCTAssertEqual(w.extra.templates.unattributedHangsToday, 5)
        XCTAssertEqual(w.own.templates.currentMax(for: GripSpec()), 40)
        XCTAssertEqual(w.extra.templates.currentMax(for: GripSpec()), 25)
    }

    // MARK: - Reminders are yours

    /// Every way a routine can be written in an extra's store, with yours written last as
    /// the fence: replans run in order, so once yours has landed nothing is still on its way.
    func testAnExtraProfileNeverReachesTheReminderPlanner() async throws {
        let w = try makeWorld()
        w.settings.remindsOnThisDevice = true
        let theirs = w.extra.templates

        let created = try XCTUnwrap(theirs.create(reminding("Theirs")))
        XCTAssertFalse(created.remindersEnabled)
        XCTAssertEqual(theirs.draft(editing: created).reminders, reminding("Theirs").normalized.reminders,
                       "the times are kept; only the switch is off")
        XCTAssertTrue(theirs.update(created, with: reminding("Theirs, edited")))
        XCTAssertFalse(created.remindersEnabled)
        let copy = try XCTUnwrap(theirs.duplicate(created))
        XCTAssertFalse(copy.remindersEnabled)
        let imported = try XCTUnwrap(theirs.importRoutine(reminding("Scanned")))
        XCTAssertFalse(imported.remindersEnabled)

        // A row that somehow has them on (a restored file, say) comes back from Undo off.
        created.remindersEnabled = true
        XCTAssertTrue(theirs.delete(created))
        theirs.undoDelete()
        let all = try ModelContext(w.extra.container).fetch(FetchDescriptor<SessionTemplate>())
        XCTAssertEqual(all.count, 3)
        XCTAssertTrue(all.allSatisfy { !$0.remindersEnabled })

        theirs.reminderDeviceSettingChanged()
        theirs.refreshIfDayChanged()
        w.clock.advance(to: w.clock.today + 1)

        XCTAssertFalse(w.settings.didAskNotificationPermission,
                       "a routine that can remind nobody must not raise the permission alert")

        w.settings.didAskNotificationPermission = true
        let mine = try XCTUnwrap(w.own.templates.create(reminding("Mine")))
        try await waitUntil { w.reminders.plans.last?.map(\.id) == [mine.id] }
        XCTAssertTrue(mine.remindersEnabled)
        XCTAssertTrue(w.reminders.plans.flatMap { $0 }.allSatisfy { $0.id == mine.id },
                      "every plan that reached the planner is of your routines alone")
    }

    // MARK: - Nothing of yours moved

    /// The raw keys, spelled out: renaming one loses a body weight or a half-built routine
    /// that is already on somebody's phone.
    func testYourSettingsAreReadFromAndWrittenToTheirOldKeys() throws {
        let defaults = try suite()
        let routine = UUID()
        let draft = Data([1, 2, 3])
        // As the released app left them.
        defaults.set(71.5, forKey: "bodyWeightKg")
        defaults.set(routine.uuidString, forKey: "lastStartedRoutineID")
        defaults.set(20_700, forKey: "lastStartedDayRaw")
        defaults.set(draft, forKey: "draftStash")

        let personal = PersonalSettings(defaults: defaults)
        XCTAssertEqual(personal.bodyWeightKg, 71.5)
        XCTAssertEqual(personal.lastStartedRoutineID, routine)
        XCTAssertEqual(personal.lastStartedDayRaw, 20_700)
        XCTAssertEqual(personal.draftStash, draft)

        let next = UUID()
        personal.bodyWeightKg = 72
        personal.lastStartedRoutineID = next
        personal.lastStartedDayRaw = 20_701
        personal.draftStash = Data([4])
        XCTAssertEqual(defaults.double(forKey: "bodyWeightKg"), 72)
        XCTAssertEqual(defaults.string(forKey: "lastStartedRoutineID"), next.uuidString)
        XCTAssertEqual(defaults.integer(forKey: "lastStartedDayRaw"), 20_701)
        XCTAssertEqual(defaults.data(forKey: "draftStash"), Data([4]))

        personal.bodyWeightKg = nil
        personal.lastStartedRoutineID = nil
        personal.draftStash = nil
        for key in ["bodyWeightKg", "lastStartedRoutineID", "draftStash"] {
            XCTAssertNil(defaults.object(forKey: key), key)
        }

        defaults.set("none", forKey: "bodyWeightKg")
        XCTAssertNil(PersonalSettings(defaults: defaults).bodyWeightKg)
        defaults.set(0.0, forKey: "bodyWeightKg")
        XCTAssertNil(PersonalSettings(defaults: defaults).bodyWeightKg)
    }

    /// The device's own settings and yours still share one place, so neither can have been
    /// left behind in a file nobody reads.
    func testYourSettingsLiveBesideTheDevicesInTheAppGroup() throws {
        let shared = try XCTUnwrap(AppGroup.defaults)
        let before = shared.object(forKey: "bodyWeightKg")
        addTeardownBlock { AppGroup.defaults?.set(before, forKey: "bodyWeightKg") }
        PersonalSettings().bodyWeightKg = 63.25
        XCTAssertEqual(shared.double(forKey: "bodyWeightKg"), 63.25)
    }

    func testYourUnsavedSessionsStayInTheirOldFolder() {
        XCTAssertEqual(UnsavedSessionDraftStore.standard.directory.standardizedFileURL,
                       URL.applicationSupportDirectory
                           .appending(path: "unsaved-sessions", directoryHint: .isDirectory)
                           .standardizedFileURL)
    }

    /// Your database's name, and the order its places are tried in. The configurations are
    /// read rather than opened: the host app already has the real one open.
    func testYourDatabaseIsOpenedUnderItsFrozenNameAndSyncsFirst() {
        let rungs = ProfileStorage.ownConfigurations()
        XCTAssertEqual(rungs.map(\.mode), [.cloud, .localOnly, .isolated])
        for rung in rungs {
            XCTAssertEqual(rung.configuration.name, "Doigt")
            XCTAssertEqual(rung.configuration.url.lastPathComponent, "Doigt.store")
        }
        XCTAssertEqual(rungs[0].configuration.cloudKitContainerIdentifier, AppGroup.cloudContainer)
        XCTAssertNil(rungs[1].configuration.cloudKitContainerIdentifier)
        XCTAssertNil(rungs[2].configuration.cloudKitContainerIdentifier)
        // Spelled out as the released app opened it, so the file cannot move under anyone.
        let released = ModelConfiguration("Doigt", schema: ProfileStorage.schema,
                                          groupContainer: .identifier(AppGroup.id),
                                          cloudKitDatabase: .private(AppGroup.cloudContainer))
        XCTAssertEqual(rungs[0].configuration.url, released.url)
        XCTAssertEqual(rungs[1].configuration.url, released.url,
                       "without iCloud it is still the same file")
    }

    // MARK: - An extra's settings and unsaved sessions

    func testAnExtraProfilesSettingsStayInItsFolder() throws {
        let w = try makeWorld()
        w.own.personal.bodyWeightKg = 70
        let routine = try XCTUnwrap(w.extra.templates.create(reminding("Theirs")))
        w.extra.templates.noteSessionStarted(routine)
        w.extra.templates.stashDraft(reminding("Half built"))
        w.extra.personal.bodyWeightKg = 55

        XCTAssertEqual(w.own.personal.bodyWeightKg, 70)
        XCTAssertNil(w.own.personal.lastStartedRoutineID)
        XCTAssertNil(w.own.templates.suggestedRoutineID)
        XCTAssertNil(w.own.templates.restoreDraft())

        let again = PersonalSettings(file: w.extraFolder.appending(path: "personal.plist"))
        XCTAssertEqual(again.bodyWeightKg, 55)
        XCTAssertEqual(again.lastStartedRoutineID, routine.id)
        XCTAssertEqual(again.lastStartedDayRaw, w.clock.today.raw)
        XCTAssertEqual(again.draftStash, w.extra.personal.draftStash)
        XCTAssertNotNil(again.draftStash)

        w.extra.templates.clearDraft()
        w.extra.personal.bodyWeightKg = nil
        let cleared = PersonalSettings(file: w.extraFolder.appending(path: "personal.plist"))
        XCTAssertNil(cleared.draftStash)
        XCTAssertNil(cleared.bodyWeightKg)
        XCTAssertEqual(cleared.lastStartedRoutineID, routine.id)
    }

    func testEachProfileKeepsItsOwnUnsavedSessions() throws {
        let w = try makeWorld()
        let store = w.extra.templates.unsavedSessions
        XCTAssertTrue(store.directory.path.hasPrefix(w.extraFolder.path))
        let draft = UnsavedSessionDraft(id: UUID(), plan: RoutineDraft.starter.plan, reps: [],
                                        startedAt: .now, finishedAt: .now, templateID: nil,
                                        templateName: "Theirs")
        try store.write(draft)
        XCTAssertNotNil(store.load(id: draft.id))
        XCTAssertNil(w.own.templates.unsavedSessions.load(id: draft.id))
    }

    // MARK: - The day turns for everybody

    func testANewDayReachesEveryOpenStore() throws {
        let w = try makeWorld()
        XCTAssertNotNil(w.own.templates.recordLoggedSession(.hangManual))
        XCTAssertNotNil(w.extra.templates.recordLoggedSession(.hangManual))
        XCTAssertEqual(w.own.templates.unattributedHangsToday, 1)
        XCTAssertEqual(w.extra.templates.unattributedHangsToday, 1)

        w.clock.advance(to: w.clock.today + 1)
        XCTAssertEqual(w.own.templates.unattributedHangsToday, 0)
        XCTAssertEqual(w.extra.templates.unattributedHangsToday, 0)
    }

    // MARK: - Whose is on screen

    func testYoursIsOnScreenFirstAndStaysOpen() throws {
        let w = try makeWorld()
        let (profiles, extra) = people(in: w)
        XCTAssertTrue(profiles.active === w.own)
        profiles.show(extra.id)
        XCTAssertTrue(profiles.active === extra)
        XCTAssertTrue(profiles.own === w.own)
        XCTAssertNotNil(w.own.templates.create(reminding("Still open")))
        profiles.show(.own)
        XCTAssertTrue(profiles.active === w.own)
    }

    /// The real tabs, moved between two databases over and over while both are written to:
    /// a view left holding the other person's row dies here.
    func testTheTabsMoveBetweenTwoDatabases() async throws {
        let w = try makeWorld()
        let (profiles, extra) = people(in: w)
        XCTAssertNotNil(w.own.templates.create(reminding("Mine")))
        XCTAssertNotNil(extra.templates.create(reminding("Theirs")))
        let probe = RoutineProbe()
        let view = AppRootView()
            .background { ProfileProbeView(profiles: profiles, probe: probe) }
            .environment(w.clock)
            .environment(w.settings)
            .environment(profiles)
            .environment(ReminderTaps())
            .environment(DeviceStore())
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: view)
        window.makeKeyAndVisible()
        defer { window.isHidden = true }

        try await waitUntil { probe.names == ["Mine"] }
        for round in 0..<10 {
            profiles.show(extra.id)
            try await waitUntil { probe.names == ["Theirs"] }
            XCTAssertNotNil(w.own.templates.recordLoggedSession(.hangManual), "round \(round)")
            profiles.show(.own)
            try await waitUntil { probe.names == ["Mine"] }
            XCTAssertNotNil(extra.templates.recordLoggedSession(.hangManual), "round \(round)")
        }
        XCTAssertEqual(w.own.templates.unattributedHangsToday, 10)
        XCTAssertEqual(extra.templates.unattributedHangsToday, 10)
    }

    // MARK: - A reminder tap

    func testOnlyAReminderOfThisAppsIsATap() {
        let taps = ReminderTaps()
        taps.opened(notification: "something.else")
        XCTAssertFalse(taps.isPending)

        taps.opened(notification: ReminderPlanner.identifier(
            routine: UUID(), slot: ReminderTime(hour: 7, minute: 30)))
        XCTAssertTrue(taps.isPending)
        XCTAssertTrue(taps.claim())
        XCTAssertFalse(taps.claim(), "one tap is answered once")
    }

    func testTheAppDelegateListensForReminderTaps() {
        XCTAssertTrue(UNUserNotificationCenter.current().delegate is DoigtAppDelegate)
    }
}

/// What a `@Query` inside the profile on screen actually reads.
@MainActor
private final class RoutineProbe { var names: [String] = [] }

private struct ProfileProbeView: View {
    let profiles: Profiles
    let probe: RoutineProbe
    var body: some View { Rows(probe: probe).world(of: profiles.active) }

    private struct Rows: View {
        let probe: RoutineProbe
        @Query private var routines: [SessionTemplate]
        var body: some View {
            Color.clear.onChange(of: routines.map(\.name), initial: true) { _, names in
                probe.names = names
            }
        }
    }
}
