// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import SwiftUI
import XCTest
@testable import Doigt

/// Settings' Vibration switch: on for every existing install, and off means a session asks
/// the motor for nothing. Every "off" here is run once more with the switch on, so a silence
/// is never a test that was not listening.
@MainActor
final class SessionVibrationTests: XCTestCase {
    /// Where the app itself keeps the switch: the session screens read it there.
    private let shared = AppGroup.defaults ?? .standard
    private var window: UIWindow?

    override func setUp() async throws {
        let before = [SessionVibration.enabledKey, CueSoundLevel.enabledKey].map { ($0, shared.object(forKey: $0)) }
        addTeardownBlock { @MainActor [shared] in
            for (key, value) in before {
                if let value { shared.set(value, forKey: key) } else { shared.removeObject(forKey: key) }
            }
        }
        // Tones are not what is under test, and they would wake the audio session.
        shared.set(false, forKey: CueSoundLevel.enabledKey)
    }

    override func tearDown() async throws {
        window?.isHidden = true
        window = nil
    }

    // MARK: - The switch

    func testAnUntouchedDeviceVibratesAndTheChoiceSurvivesARelaunch() throws {
        let suite = "SessionVibrationTests." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let settings = SettingsStore(defaults: defaults)
        XCTAssertTrue(settings.sessionVibrationEnabled)
        XCTAssertTrue(SessionVibration.isOn(in: defaults))

        settings.sessionVibrationEnabled = false
        XCTAssertFalse(SettingsStore(defaults: defaults).sessionVibrationEnabled)
        XCTAssertFalse(SessionVibration.isOn(in: defaults))
        XCTAssertTrue(settings.cueSoundEnabled, "the tones have a switch of their own")
    }

    // MARK: - The cues

    /// Every cue the engine has, from a workout with a slip, a lost link and a skip in it.
    func testAWholeWorkoutsCuesAskForNothingWithTheSwitchOff() {
        let cues = Self.eventfulWorkout()
        XCTAssertEqual(asked(by: cues, vibration: false), [])
        let on = asked(by: cues, vibration: true)
        XCTAssertEqual(on.count, cues.filter(Self.isFelt).count)
        XCTAssertEqual(Set(on), [.crisp, .crispStrong, .soft, .ramp, .buzz, .buzzSoft, .heavyDouble])
    }

    /// All 24 pulls of a critical force test, through the session that plays them.
    func testAWholeCriticalForceTestsCuesAskForNothingWithTheSwitchOff() {
        for vibration in [true, false] {
            shared.set(vibration, forKey: SessionVibration.enabledKey)
            var asked = 0
            var wall: TimeInterval = 10_000
            let session = CriticalForceSession(cues: CuePlayer { _ in asked += 1 }, now: { wall })
            session.arm()
            for step in 0..<(24 * 10 * 20) {
                let seconds = Double(step) / 20
                wall = 10_000 + seconds
                session.receive(kg: seconds.truncatingRemainder(dividingBy: 10) < 7 ? 20 : 0, at: wall)
                session.tick()
            }
            XCTAssertEqual(session.phase, .finished)
            // 24 pulls, 24 bells, two counted seconds in each of the 23 rests, and the end.
            XCTAssertEqual(asked, vibration ? 24 + 24 + 23 * 2 + 1 : 0)
            session.end()
        }
    }

    // MARK: - The screens

    /// A whole session on the real runner screen, on the real clock, cues and all.
    func testAWholeSessionOnTheRunnerAsksForNothingWithTheSwitchOff() async throws {
        for vibration in [true, false] {
            shared.set(vibration, forKey: SessionVibration.enabledKey)
            let generators = FeedbackSpy()
            defer { generators.stop() }
            var asked = 0
            let device = DeviceStore(client: RecordingProgressorClient())
            var draft = RoutineDraft.blank(named: "Quick")
            draft.plan.sets = [SetPlan(repsPerSide: 1)]
            draft.plan.handMode = .alternateEachRep
            draft.plan.holdSeconds = 1
            draft.plan.restSeconds = 1
            draft.plan.leadInSeconds = 1
            let template = SessionTemplate(draft: draft, sortIndex: 0)
            let session = RunnerSession(template: template, device: device, timerOnly: true,
                                        liveActivity: RunnerActivityRecorder(),
                                        cues: CuePlayer { _ in asked += 1 }, draftStore: nil)
            try host(RunnerView(template: template, timerOnly: true, previewSession: session), device: device)
            session.begin()
            try await waitUntil { session.isFinished }
            if vibration { try await waitUntil { generators.asked == [.impact, .selection] } }
            try await Task.sleep(for: .milliseconds(300))
            XCTAssertEqual(asked > 0, vibration)
            XCTAssertEqual(generators.asked, vibration ? [.impact, .selection] : [])
        }
    }

    func testStartingACriticalForceTestAsksForNothingWithTheSwitchOff() async throws {
        for vibration in [true, false] {
            shared.set(vibration, forKey: SessionVibration.enabledKey)
            let generators = FeedbackSpy()
            defer { generators.stop() }
            let device = DeviceStore(client: RecordingProgressorClient())
            device.connect()
            let visit = CriticalForceVisit(grip: GripSpec(), hands: .single(.left))
            try host(CriticalForceTestView(visit: visit), device: device)
            try await Task.sleep(for: .milliseconds(300))
            visit.start(device: device)
            XCTAssertEqual(visit.armings, 1)
            if vibration { try await waitUntil { generators.asked == [.impact] } }
            try await Task.sleep(for: .milliseconds(300))
            XCTAssertEqual(generators.asked, vibration ? [.impact] : [])
        }
    }

    func testAMaxTestAsksForNothingWithTheSwitchOff() async throws {
        for vibration in [true, false] {
            shared.set(vibration, forKey: SessionVibration.enabledKey)
            let generators = FeedbackSpy()
            defer { generators.stop() }
            let device = DeviceStore(client: RecordingProgressorClient())
            device.connect()
            try host(MaxMeasureView(grip: GripSpec()) { _ in nil }, device: device)
            try await waitUntil { device.onTracePoint != nil }
            var t = 1_000.0
            for kg in [20.0, 0, 25, 0, 30, 0] {
                for _ in 0..<30 {
                    device.onTracePoint?(DeviceStore.TracePoint(kg: kg, t: t))
                    t += 0.05
                }
                try await Task.sleep(for: .milliseconds(100))
            }
            if vibration { try await waitUntil { generators.asked == [.notification] } }
            XCTAssertEqual(generators.asked, vibration ? [.notification] : [])
        }
    }

    // MARK: - Fixtures

    private func asked(by cues: [RunnerCue], vibration: Bool) -> [CueHaptic] {
        shared.set(vibration, forKey: SessionVibration.enabledKey)
        var asked: [CueHaptic] = []
        let player = CuePlayer { asked.append($0) }
        player.begin()
        cues.forEach(player.play)
        player.end()
        return asked
    }

    /// Everything but the seconds of a countdown nobody is told about.
    private static func isFelt(_ cue: RunnerCue) -> Bool {
        switch cue {
        case .leadInTick(let seconds), .restTick(let seconds): (1...3).contains(seconds)
        default: true
        }
    }

    private static func eventfulWorkout() -> [RunnerCue] {
        var plan = SessionPlan()
        plan.sets = [SetPlan(repsPerSide: 2), SetPlan(repsPerSide: 1)]
        plan.holdSeconds = 4
        plan.restSeconds = 5
        plan.setBreakSeconds = 10
        plan.leadInSeconds = 5
        var driver = SessionDriver(plan)
        driver.send(.start)
        driver.wait(5)
        driver.pull()
        driver.letGo()
        driver.wait(5)
        // Slips, then grips again and finishes.
        driver.hold(20, for: 1)
        driver.hold(0.2, for: 1)
        driver.pull()
        driver.letGo()
        driver.wait(5)
        driver.hold(20, for: 1)
        driver.send(.connectionLost)
        driver.wait(1)
        driver.send(.connectionRestored)
        driver.send(.skipRep)
        while !driver.runner.isFinished {
            driver.letGo()
            driver.wait(15)
            driver.pull()
        }
        return driver.cues
    }

    private func host(_ view: some View, device: DeviceStore) throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let container = try ModelContainer(for: TestFixtures.schema, configurations:
            ModelConfiguration(schema: TestFixtures.schema, isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let settings = SettingsStore()
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: view
            .environment(device)
            .environment(settings)
            .environment(PersonalSettings())
            .environment(TemplateStore(context: container.mainContext, clock: DayClock(), settings: settings))
            .modelContainer(container))
        self.window = window
        window.makeKeyAndVisible()
    }
}

/// Which of UIKit's feedback generators were asked for anything, whoever asked:
/// `.sensoryFeedback` ends there.
@MainActor
private final class FeedbackSpy {
    enum Generator { case impact, selection, notification }

    private(set) var asked: Set<Generator> = []
    private var originals: [(method: Method, body: IMP)] = []

    init() {
        listen(.impact, UIImpactFeedbackGenerator.self, "impactOccurred", "impactOccurredWithIntensity:",
               "impactOccurredAtLocation:", "impactOccurredWithIntensity:atLocation:")
        listen(.selection, UISelectionFeedbackGenerator.self, "selectionChanged", "selectionChangedAtLocation:")
        listen(.notification, UINotificationFeedbackGenerator.self,
               "notificationOccurred:", "notificationOccurred:atLocation:")
    }

    func stop() {
        originals.forEach { method_setImplementation($0.method, $0.body) }
        originals = []
    }

    private func listen(_ generator: Generator, _ type: AnyClass, _ names: String...) {
        for name in names {
            guard let method = class_getInstanceMethod(type, NSSelectorFromString(name)) else { continue }
            let heard: @convention(block) (AnyObject) -> Void = { [weak self] _ in
                MainActor.assumeIsolated { _ = self?.asked.insert(generator) }
            }
            originals.append((method, method_setImplementation(method, imp_implementationWithBlock(heard))))
        }
    }
}
