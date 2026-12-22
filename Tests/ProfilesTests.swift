// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import SwiftUI
import XCTest
@testable import Doigt

/// Who trains on this device: the list, the names, who is on screen, and what a delete
/// leaves behind. A "launch" here is a new `Profiles` over the same folders, which is all
/// the app itself does.
@MainActor
final class ProfilesTests: XCTestCase {
    private var root: URL!
    private var folders: ProfileFolders { ProfileFolders(root: root.appending(path: "Profiles")) }
    private var clock: DayClock!
    private var settings: SettingsStore!
    private var reminders: ReminderRecorder!
    private var own: Profile!
    /// Held here: a scene keeps no window alive that is not on screen yet.
    private var window: UIWindow?

    override func setUp() async throws {
        root = URL.temporaryDirectory.appending(path: "profiles-\(UUID().uuidString)", directoryHint: .isDirectory)
        let suite = "ProfilesTests." + UUID().uuidString
        addTeardownBlock { UserDefaults.standard.removePersistentDomain(forName: suite) }
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        clock = DayClock()
        settings = SettingsStore(defaults: defaults)
        settings.didAskNotificationPermission = true
        reminders = ReminderRecorder()
        let home = root.appending(path: "yours")
        own = Profile.own(container: try ProfileStorage.openExtra(in: home), storageMode: .localOnly,
                          clock: clock, settings: settings, personal: PersonalSettings(defaults: defaults),
                          reminders: reminders.planner,
                          unsavedSessions: UnsavedSessionDraftStore(directory: home.appending(path: "unsaved")))
    }

    override func tearDown() async throws {
        window?.isHidden = true
        window = nil
        own = nil
        try? FileManager.default.removeItem(at: root)
    }

    private func launch(undoWindow: Duration = .seconds(600)) -> Profiles {
        Profiles(own: own, folders: folders, clock: clock, settings: settings, undoWindow: undoWindow)
    }

    private func routine(_ name: String, reminding: Bool = false) -> RoutineDraft {
        var draft = RoutineDraft.starter
        draft.plan.name = name
        draft.remindersEnabled = reminding
        return draft
    }

    /// Somebody with something in every place a person's things are kept.
    private func addAlex(to profiles: Profiles) throws -> UUID {
        profiles.add("Alex")
        let alex = profiles.active
        XCTAssertNotNil(alex.templates.create(routine("Alex's")))
        XCTAssertNotNil(alex.templates.recordLoggedSession(.hangManual))
        alex.personal.bodyWeightKg = 60
        alex.templates.stashDraft(routine("Half built"))
        try alex.templates.unsavedSessions.write(
            UnsavedSessionDraft(id: UUID(), plan: RoutineDraft.starter.plan, reps: [], startedAt: .now,
                                finishedAt: .now, templateID: nil, templateName: "Alex's"))
        return try XCTUnwrap(alex.id.extra)
    }

    private func routineNames(_ profile: Profile) throws -> [String] {
        try ModelContext(profile.container).fetch(FetchDescriptor<SessionTemplate>()).map(\.name).sorted()
    }

    private func exists(_ url: URL) -> Bool { FileManager.default.fileExists(atPath: url.path) }

    /// Every file under a folder with its bytes, to prove that nothing in it was touched.
    private func contents(of folder: URL) throws -> [String: Data] {
        var found: [String: Data] = [:]
        for case let file as URL in try XCTUnwrap(FileManager.default.enumerator(at: folder, includingPropertiesForKeys: nil)) {
            if let data = try? Data(contentsOf: file) { found[file.path] = data }
        }
        return found
    }

    // MARK: - Names and the list

    func testWithNobodyElseThereIsOnlyYouAndNothingOnDisk() {
        let profiles = launch()
        XCTAssertEqual(profiles.people.map(\.id), [.own])
        XCTAssertEqual(profiles.people.first?.name, "Me")
        XCTAssertNil(profiles.extraName)
        XCTAssertTrue(profiles.active === own)
        XCTAssertFalse(exists(folders.root))
    }

    func testSomebodyAddedIsOnScreenAtOnceAndTheNextLaunchOpensOnThem() throws {
        let profiles = launch()
        profiles.add("  Alex\n")
        XCTAssertEqual(profiles.people.map(\.name), ["Me", "Alex"])
        XCTAssertEqual(profiles.extraName, "Alex")
        XCTAssertNotNil(profiles.active.templates.create(routine("Alex's")))
        XCTAssertEqual(profiles.active.templates.storageMode, .deviceOnly)

        let next = launch()
        XCTAssertEqual(next.extraName, "Alex")
        XCTAssertEqual(try routineNames(next.active), ["Alex's"])
        XCTAssertTrue(next.own === own)
        XCTAssertNotNil(next.own.templates.create(routine("Mine")), "yours is open behind them")
        XCTAssertEqual(try routineNames(next.active), ["Alex's"])

        next.show(.own)
        XCTAssertNil(launch().extraName, "and on you once you were the last on screen")
    }

    func testPeopleAreListedInTheOrderTheyWereAdded() {
        let profiles = launch()
        for name in ["Zoe", "Alex", "Mia"] { profiles.add(name) }
        XCTAssertEqual(launch().people.map(\.name), ["Me", "Zoe", "Alex", "Mia"])
    }

    func testARenameIsKeptForYouAndForThem() {
        let profiles = launch()
        profiles.rename("Nour")
        XCTAssertEqual(profiles.people.map(\.name), ["Nour"])
        XCTAssertNil(profiles.extraName, "your name is never on the tabs")
        profiles.add("Alex")
        profiles.rename("Alexandre")
        XCTAssertEqual(profiles.extraName, "Alexandre")
        XCTAssertEqual(launch().people.map(\.name), ["Nour", "Alexandre"])
    }

    /// A folder is somebody's training whatever became of the small file in it.
    func testAFolderWithoutAReadableCardIsStillSomebody() throws {
        let profiles = launch()
        let id = try addAlex(to: profiles)
        let card = folders.folder(of: id).appending(path: "profile.plist")

        for damage in [Data("{".utf8), nil] {
            if let damage { try damage.write(to: card) } else { try FileManager.default.removeItem(at: card) }
            let next = launch()
            XCTAssertEqual(next.people.map(\.name), ["Me", "Profile"])
            XCTAssertEqual(next.extraName, "Profile")
            XCTAssertEqual(try routineNames(next.active), ["Alex's"])
        }

        let next = launch()
        next.rename("Alex")
        XCTAssertEqual(launch().people.map(\.name), ["Me", "Alex"])
    }

    // MARK: - Who is open

    /// Released, a database takes the rows a screen or an undo still holds with it.
    func testSomebodyOnceShownStaysOpenForTheRun() throws {
        let profiles = launch()
        let id = try addAlex(to: profiles)
        weak var alex = profiles.active
        profiles.show(.own)
        XCTAssertNotNil(alex)
        profiles.show(.extra(id))
        XCTAssertTrue(profiles.active === alex)
        profiles.deleteActive()
        XCTAssertNotNil(alex, "not even a delete closes it while the app runs")
    }

    func testTheAppComingBackRefreshesEverybodyWhoIsOpen() {
        let profiles = launch()
        profiles.add("Alex")
        let alex = profiles.active
        profiles.show(.own)
        XCTAssertNotNil(own.templates.recordLoggedSession(.hangManual))
        XCTAssertNotNil(alex.templates.recordLoggedSession(.hangManual))
        clock.advance(to: clock.today + 1)
        profiles.refreshIfDayChanged()
        XCTAssertEqual(own.templates.unattributedHangsToday, 0)
        XCTAssertEqual(alex.templates.unattributedHangsToday, 0)
    }

    /// Your reminders are planned again from YOUR routines while somebody else is on screen,
    /// and theirs are in no plan.
    func testRemindersStayYoursWithSomebodyElseOnScreen() async throws {
        settings.remindsOnThisDevice = true
        let mine = try XCTUnwrap(own.templates.create(routine("Mine", reminding: true)))
        let profiles = launch()
        profiles.add("Alex")
        let theirs = try XCTUnwrap(profiles.active.templates.create(routine("Alex's", reminding: true)))
        XCTAssertFalse(theirs.remindersEnabled)
        profiles.refreshIfDayChanged()
        profiles.own.templates.reminderDeviceSettingChanged()
        try await waitUntil { self.reminders.plans.last?.map(\.id) == [mine.id] }
        XCTAssertTrue(reminders.plans.flatMap { $0 }.allSatisfy { $0.id == mine.id })
    }

    // MARK: - Somebody who cannot be opened

    func testSomebodyWhoCannotBeOpenedLeavesYouOnScreenAndNothingOfTheirsTouched() throws {
        let id = try addAlex(to: launch())
        // The database becomes a FOLDER: refused by every file system call, whatever SQLite
        // makes of damaged bytes on a given day.
        let folder = folders.folder(of: id)
        let store = folder.appending(path: "Doigt.store")
        let aside = root.appending(path: "aside")
        try FileManager.default.moveItem(at: store, to: aside)
        for suffix in ["-wal", "-shm"] { try? FileManager.default.removeItem(atPath: store.path + suffix) }
        try FileManager.default.createDirectory(at: store, withIntermediateDirectories: false)
        let before = try contents(of: folder)

        let next = launch()
        XCTAssertTrue(next.active === own)
        XCTAssertEqual(next.problem, .couldNotOpen)
        XCTAssertEqual(next.people.map(\.name), ["Me", "Alex"], "still in the list")
        XCTAssertEqual(folders.notes().lastShown, id, "still the one to open on")
        XCTAssertEqual(try contents(of: folder), before)
        let waiting = UnsavedSessionDraftStore(directory: folder.appending(path: "unsaved-sessions"))
        XCTAssertEqual(waiting.all().count, 1, "their unsaved session is still waiting")

        // Asked for from the menu: whoever is on screen stays.
        next.problem = nil
        next.add("Mia")
        XCTAssertFalse(next.show(.extra(id)))
        XCTAssertEqual(next.problem, .couldNotOpen)
        XCTAssertEqual(next.extraName, "Mia")

        // Back in one piece, they open like anybody else.
        try FileManager.default.removeItem(at: store)
        try FileManager.default.moveItem(at: aside, to: store)
        XCTAssertTrue(next.show(.extra(id)))
        XCTAssertEqual(next.extraName, "Alex")
    }

    /// A damaged file rather than a missing one.
    func testADamagedDatabaseIsNeitherOpenedNorReplaced() throws {
        let id = try addAlex(to: launch())
        let store = folders.folder(of: id).appending(path: "Doigt.store")
        for suffix in ["-wal", "-shm"] { try? FileManager.default.removeItem(atPath: store.path + suffix) }
        let damage = Data(repeating: 7, count: 8192)
        try damage.write(to: store)
        let next = launch()
        XCTAssertTrue(next.active === own)
        XCTAssertEqual(next.problem, .couldNotOpen)
        XCTAssertEqual(try Data(contentsOf: store), damage)
    }

    // MARK: - Deleting

    /// The mark could not be written, which is as far as a run killed before it gets.
    func testKilledBeforeTheMarkNothingIsDeleted() throws {
        let profiles = launch()
        let id = try addAlex(to: profiles)
        let folder = folders.folder(of: id)
        try FileManager.default.setAttributes([.posixPermissions: 0o500], ofItemAtPath: folder.path)
        profiles.deleteActive()
        try FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: folder.path)

        XCTAssertEqual(profiles.problem, .couldNotSave)
        XCTAssertNil(profiles.lastDeleted, "no Undo for something that did not happen")
        XCTAssertEqual(profiles.extraName, "Alex")
        let next = launch()
        XCTAssertEqual(next.extraName, "Alex")
        XCTAssertEqual(try routineNames(next.active), ["Alex's"])
        XCTAssertEqual(next.active.personal.bodyWeightKg, 60)
    }

    func testKilledAfterTheMarkTheNextLaunchDeletesThemAndNobodyElse() throws {
        let profiles = launch()
        XCTAssertNotNil(own.templates.create(routine("Mine")))
        own.personal.bodyWeightKg = 70
        let id = try addAlex(to: profiles)
        profiles.add("Mia")
        XCTAssertNotNil(profiles.active.templates.create(routine("Mia's")))
        profiles.show(.extra(id))

        profiles.deleteActive()
        XCTAssertTrue(profiles.active === own)
        XCTAssertEqual(profiles.lastDeleted?.name, "Alex")
        XCTAssertEqual(profiles.people.map(\.name), ["Me", "Mia"])
        XCTAssertTrue(exists(folders.folder(of: id)), "nothing goes while the app runs")

        // Killed here. The next launch has no Undo to offer, and finishes.
        let next = launch()
        XCTAssertFalse(exists(folders.folder(of: id)),
                       "the database, the unsaved sessions, the weight, the last routine and the draft")
        XCTAssertNil(next.lastDeleted)
        XCTAssertNil(next.problem)
        XCTAssertNil(next.extraName)
        XCTAssertEqual(next.people.map(\.name), ["Me", "Mia"])
        XCTAssertEqual(try routineNames(own), ["Mine"])
        XCTAssertEqual(own.personal.bodyWeightKg, 70)
        let mia = try XCTUnwrap(next.people.last)
        next.show(mia.id)
        XCTAssertEqual(try routineNames(next.active), ["Mia's"])
    }

    /// The clean-up itself can be killed: the card is the last thing to go, so what is left
    /// is still marked rather than somebody without a name.
    func testACleanUpKilledHalfwayIsFinishedByTheNextLaunch() throws {
        let profiles = launch()
        let id = try addAlex(to: profiles)
        profiles.deleteActive()
        let folder = folders.folder(of: id)
        for file in try FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)
        where file.lastPathComponent != "profile.plist" { try FileManager.default.removeItem(at: file) }
        XCTAssertEqual(launch().people.map(\.id), [.own])
        XCTAssertFalse(exists(folder))
    }

    func testUndoBringsThemBackWholeAndOnScreen() throws {
        let profiles = launch()
        let id = try addAlex(to: profiles)
        profiles.deleteActive()
        profiles.undoDelete()
        XCTAssertNil(profiles.lastDeleted)
        XCTAssertEqual(profiles.active.id, .extra(id))
        XCTAssertEqual(profiles.extraName, "Alex")

        let next = launch()
        XCTAssertEqual(next.extraName, "Alex")
        XCTAssertEqual(try routineNames(next.active), ["Alex's"])
        XCTAssertEqual(next.active.templates.unattributedHangsToday, 1)
        XCTAssertEqual(next.active.personal.bodyWeightKg, 60)
        XCTAssertNotNil(next.active.templates.restoreDraft())
        XCTAssertEqual(next.active.templates.unsavedSessions.all().count, 1)
    }

    func testTheOfferToUndoRunsOut() async throws {
        XCTAssertEqual(TemplateStore.undoWindow, .seconds(10))
        let profiles = launch(undoWindow: .milliseconds(50))
        _ = try addAlex(to: profiles)
        profiles.deleteActive()
        XCTAssertNotNil(profiles.lastDeleted)
        try await waitUntil { profiles.lastDeleted == nil }
        profiles.undoDelete()
        XCTAssertTrue(profiles.active === own)
        XCTAssertEqual(launch().people.map(\.id), [.own])
    }

    func testYoursCannotBeDeleted() throws {
        XCTAssertNotNil(own.templates.create(routine("Mine")))
        let profiles = launch()
        profiles.deleteActive()
        XCTAssertNil(profiles.lastDeleted)
        XCTAssertEqual(launch().people.map(\.id), [.own])
        XCTAssertEqual(try routineNames(own), ["Mine"])
    }

    // MARK: - A reminder tap

    /// A tap never takes the screen out from under a max test: it waits for whatever is up,
    /// then asks for you, on the tab you were on.
    func testAReminderTapWaitsForWhateverIsUp() async throws {
        let profiles = launch()
        profiles.add("Alex")
        let taps = ReminderTaps()
        let host = try host(AppRootView().environment(taps), profiles: profiles)

        let cover = UIViewController()
        cover.modalPresentationStyle = .fullScreen
        host.present(cover, animated: false)
        XCTAssertNotNil(host.presentedViewController)
        taps.opened(notification: ReminderPlanner.identifier(routine: UUID(), slot: ReminderTime(hour: 7, minute: 30)))
        try await Task.sleep(for: .seconds(1.2))
        XCTAssertEqual(profiles.extraName, "Alex")
        XCTAssertTrue(taps.isPending)

        // One thing closing is often the next one opening.
        host.dismiss(animated: false)
        let next = UIAlertController(title: "Next", message: nil, preferredStyle: .alert)
        host.present(next, animated: false)
        XCTAssertNotNil(host.presentedViewController)
        try await Task.sleep(for: .seconds(1.2))
        XCTAssertEqual(profiles.extraName, "Alex")

        host.dismiss(animated: false)
        try await waitUntil { profiles.active.id == .own }
        XCTAssertFalse(taps.isPending)
    }

    func testAReminderTapWithYouOnScreenChangesNothing() async throws {
        let profiles = launch()
        let taps = ReminderTaps()
        _ = try host(AppRootView().environment(taps), profiles: profiles)
        taps.opened(notification: ReminderPlanner.identifier(routine: UUID(), slot: ReminderTime(hour: 7, minute: 30)))
        try await waitUntil { !taps.isPending }
        XCTAssertTrue(profiles.active === own)
    }

    private func host(_ view: some View, profiles: Profiles) throws -> UIViewController {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        self.window = window
        let controller = UIHostingController(rootView: view
            .environment(clock)
            .environment(settings)
            .environment(profiles)
            .environment(DeviceStore()))
        window.rootViewController = controller
        window.makeKeyAndVisible()
        return controller
    }

    // MARK: - What leaves the app

    func testAnExtrasFilesCarryTheirName() {
        XCTAssertEqual(ExportFileName.name("get-a-grip-recent-summary.csv", for: nil), "get-a-grip-recent-summary.csv")
        XCTAssertEqual(ExportFileName.name("get-a-grip-recent-summary.csv", for: "Alex"),
                       "get-a-grip-Alex-recent-summary.csv")
        XCTAssertEqual(ExportFileName.name("get-a-grip-5-weeks.png", for: "Zoë / Ana: 2"),
                       "get-a-grip-Zoë-Ana-2-5-weeks.png")
        XCTAssertEqual(ExportFileName.name("get-a-grip-5-weeks.png", for: "김민수"), "get-a-grip-김민수-5-weeks.png")
        XCTAssertEqual(ExportFileName.name("get-a-grip-5-weeks.png", for: "../"), "get-a-grip-Profile-5-weeks.png")
        let long = ExportFileName.name("get-a-grip-5-weeks.png", for: String(repeating: "界", count: 60))
        XCTAssertEqual(long, "get-a-grip-\(String(repeating: "界", count: 40))-5-weeks.png")
        XCTAssertLessThan(long.utf8.count, 255)
    }
}
