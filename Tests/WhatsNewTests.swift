// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import SwiftUI
import XCTest
@testable import Doigt

/// Who is told what an update brought, and that they are told once. A "launch" here is a new
/// `WhatsNew` over the same defaults.
@MainActor
final class WhatsNewTests: XCTestCase {
    private var root: URL!
    private var defaults: UserDefaults!
    /// Held here: a scene keeps no window alive that is not on screen yet.
    private var window: UIWindow?

    private let key = "whatsNew.shown"

    override func setUp() async throws {
        root = URL.temporaryDirectory.appending(path: "whatsnew-\(UUID().uuidString)", directoryHint: .isDirectory)
        let suite = "WhatsNewTests." + UUID().uuidString
        addTeardownBlock { UserDefaults.standard.removePersistentDomain(forName: suite) }
        defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
    }

    override func tearDown() async throws {
        window?.isHidden = true
        window = nil
        try? FileManager.default.removeItem(at: root)
    }

    // MARK: - Who

    func testWhoIsTold() {
        let current = WhatsNew.current
        XCTAssertFalse(WhatsNew.isDue(shown: nil, hadDatabase: false), "a new install")
        XCTAssertTrue(WhatsNew.isDue(shown: nil, hadDatabase: true), "an update from before there was a number")
        for hadDatabase in [true, false] {
            XCTAssertTrue(WhatsNew.isDue(shown: current - 1, hadDatabase: hadDatabase))
            XCTAssertFalse(WhatsNew.isDue(shown: current, hadDatabase: hadDatabase))
            XCTAssertFalse(WhatsNew.isDue(shown: current + 1, hadDatabase: hadDatabase))
        }
    }

    func testANewInstallIsNeverTold() {
        XCTAssertFalse(WhatsNew(defaults: defaults) { false }.isDue)
        // Noted already, so a first launch that ended right there changes nothing.
        XCTAssertEqual(defaults.integer(forKey: key), WhatsNew.current)
        XCTAssertFalse(WhatsNew(defaults: defaults) { true }.isDue)
    }

    func testAnUpdateIsToldUntilItHasBeenSeenAndNotAgain() {
        XCTAssertTrue(WhatsNew(defaults: defaults) { true }.isDue)
        XCTAssertNil(defaults.object(forKey: key), "a launch with no free moment leaves it for the next")
        let whatsNew = WhatsNew(defaults: defaults) { true }
        XCTAssertTrue(whatsNew.isDue)
        whatsNew.appeared()
        XCTAssertFalse(whatsNew.isDue)
        XCTAssertFalse(WhatsNew(defaults: defaults) { true }.isDue)
    }

    func testTheNumberDecidesOnceThereIsOne() {
        defaults.set(WhatsNew.current - 1, forKey: key)
        XCTAssertTrue(WhatsNew(defaults: defaults) { XCTFail("the disk is not asked"); return true }.isDue)
        // From a newer version back to this one: that number stays.
        defaults.set(WhatsNew.current + 1, forKey: key)
        XCTAssertFalse(WhatsNew(defaults: defaults) { XCTFail("the disk is not asked"); return true }.isDue)
        XCTAssertEqual(defaults.integer(forKey: key), WhatsNew.current + 1)
    }

    /// The look at the disk has to come before the database is opened: opening makes the file.
    func testLookingForTheDatabaseDoesNotMakeOne() throws {
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let configurations = [(configuration: ProfileStorage.extraConfiguration(in: root), mode: StorageMode.localOnly)]
        XCTAssertFalse(ProfileStorage.exists(configurations))
        XCTAssertFalse(ProfileStorage.exists(configurations))
        _ = ProfileStorage.openOwn(configurations)
        XCTAssertTrue(ProfileStorage.exists(configurations))
    }

    func testDebugRunsAreLeftAlone() {
        for argument in ["-seedRoutine", "-previewSummary", "-mockDevice"] {
            XCTAssertFalse(WhatsNew.isDue(true, arguments: ["app", argument], underTest: false), argument)
            XCTAssertTrue(WhatsNew.isDue(false, arguments: ["app", argument, "-whatsNew"], underTest: false), argument)
        }
        XCTAssertTrue(WhatsNew.isDue(true, arguments: ["app", "-AppleLanguages", "(fr)"], underTest: false))
        XCTAssertFalse(WhatsNew.isDue(false, arguments: ["app"], underTest: false))
        XCTAssertFalse(WhatsNew.isDue(true, arguments: ["app"], underTest: true))
        // The app around these tests is one of those runs.
        let whatsNew = WhatsNew(defaults: defaults) { true }
        whatsNew.follow(.processInfo)
        XCTAssertFalse(whatsNew.isDue)
    }

    // MARK: - When

    func testItWaitsForWhateverIsUpAndIsNotToldAgainToTheNextProfile() async throws {
        let profiles = try launch()
        let whatsNew = WhatsNew(defaults: defaults) { true }
        let host = try host(whatsNew, ReminderTaps(), profiles: profiles)
        let cover = UIViewController()
        cover.modalPresentationStyle = .fullScreen
        host.present(cover, animated: false)
        try await clearTheHostApp()
        try await Task.sleep(for: .seconds(1.2))
        XCTAssertFalse(whatsNew.isUp)
        XCTAssertNil(defaults.object(forKey: key))

        host.dismiss(animated: false)
        try await waitUntil { whatsNew.isUp && !whatsNew.isDue }
        XCTAssertEqual(defaults.integer(forKey: key), WhatsNew.current)
        whatsNew.isUp = false
        try await waitUntil { host.presentedViewController == nil }

        profiles.add("Alex")
        try await Task.sleep(for: .seconds(1.2))
        XCTAssertFalse(whatsNew.isUp)
        profiles.show(.own)
        try await Task.sleep(for: .seconds(1.2))
        XCTAssertFalse(whatsNew.isUp)
        XCTAssertEqual(defaults.integer(forKey: key), WhatsNew.current)
    }

    func testAReminderTapGoesFirst() async throws {
        let profiles = try launch()
        profiles.add("Alex")
        let whatsNew = WhatsNew(defaults: defaults) { true }
        let taps = ReminderTaps()
        taps.opened(notification: ReminderPlanner.identifier(routine: UUID(), slot: ReminderTime(hour: 7, minute: 30)))
        _ = try host(whatsNew, taps, profiles: profiles)
        try await clearTheHostApp()
        try await waitUntil(timeout: .seconds(6)) { whatsNew.isUp }
        XCTAssertFalse(taps.isPending)
        XCTAssertEqual(profiles.active.id, .own, "and it is over your Today that it is told")
    }

    /// A rebuilt screen, which is what a change of size or of person can come to.
    func testARebuiltScreenNeitherLosesItNorShowsItTwice() async throws {
        let profiles = try launch()
        let whatsNew = WhatsNew(defaults: defaults) { true }
        _ = try host(whatsNew, ReminderTaps(), profiles: profiles)
        try await clearTheHostApp()
        try await waitUntil { whatsNew.isUp && !whatsNew.isDue }

        window?.isHidden = true
        var next = try host(whatsNew, ReminderTaps(), profiles: profiles)
        try await waitUntil { next.presentedViewController != nil }
        whatsNew.isUp = false
        try await waitUntil { next.presentedViewController == nil }

        window?.isHidden = true
        next = try host(whatsNew, ReminderTaps(), profiles: profiles)
        try await Task.sleep(for: .seconds(1.2))
        XCTAssertNil(next.presentedViewController)
    }

    // MARK: - Helpers

    private func launch() throws -> Profiles {
        let clock = DayClock()
        let settings = SettingsStore(defaults: defaults)
        let home = root.appending(path: "yours")
        let own = Profile.own(container: try ProfileStorage.openExtra(in: home), storageMode: .localOnly,
                              iCloud: ICloudArrival(defaults: defaults), clock: clock, settings: settings,
                              personal: PersonalSettings(defaults: defaults), reminders: ReminderRecorder().planner,
                              unsavedSessions: UnsavedSessionDraftStore(directory: home.appending(path: "unsaved")))
        return Profiles(own: own, folders: ProfileFolders(root: root.appending(path: "Profiles")),
                        clock: clock, settings: settings)
    }

    private func host(_ whatsNew: WhatsNew, _ taps: ReminderTaps, profiles: Profiles) throws -> UIViewController {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        self.window = window
        let controller = UIHostingController(rootView: AppRootView()
            .environment(whatsNew)
            .environment(taps)
            .environment(DayClock())
            .environment(SettingsStore(defaults: defaults))
            .environment(profiles)
            .environment(DeviceStore())
            .environment(\.scenePhase, .active))
        window.rootViewController = controller
        window.makeKeyAndVisible()
        return controller
    }

    /// The app these tests run inside asks about a session an earlier run on this simulator
    /// left unsaved, and that alert is one of the things this waits for.
    private func clearTheHostApp() async throws {
        let others = try XCTUnwrap(window?.windowScene).windows.filter { $0 !== window }
        try await waitUntil {
            others.forEach { $0.rootViewController?.dismiss(animated: false) }
            return others.allSatisfy { $0.rootViewController?.presentedViewController == nil }
        }
    }
}
