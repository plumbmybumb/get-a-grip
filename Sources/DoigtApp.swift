// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import SwiftUI
import UIKit

@main
struct DoigtApp: App {
    @Environment(\.scenePhase) private var scenePhase
    /// Only for the runtime orientation mask and the reminder taps — see its file.
    @UIApplicationDelegateAdaptor(DoigtAppDelegate.self) private var appDelegate

    @State private var clock: DayClock
    @State private var settings: SettingsStore
    /// Holds the databases open: yours for the whole run, whoever is on screen.
    @State private var profiles: Profiles
    @State private var device = DeviceStore()
    @State private var whatsNew: WhatsNew
    #if DEBUG
    @State private var showSummaryPreview = ProcessInfo.processInfo.arguments.contains("-previewSummary")
    #endif

    init() {
        AppBackground.prepare()
        SessionActivityController.clearOrphanedActivities()
        BackupTransfer.discardLeftovers()
        // Listening before there is a database for iCloud to bring anything to.
        #if DEBUG
        let iCloud = DebugBackup.arrival()
        #else
        let iCloud = ICloudArrival()
        #endif
        let configurations = ProfileStorage.ownConfigurations()
        let whatsNew = WhatsNew(hadDatabase: { ProfileStorage.exists(configurations) })
        let (container, mode) = ProfileStorage.openOwn(configurations)
        let clock = DayClock()
        // An iPad is the second device, not the one in the pocket at 19:30 — it stays
        // quiet until Settings says otherwise. The one idiom read in the app, and it only
        // seeds a preference the person can flip.
        let settings = SettingsStore(remindersDefault: UIDevice.current.userInterfaceIdiom != .pad)

        #if DEBUG
        // Seeded BEFORE the store is built, so `TemplateStore.init`'s first
        // `syncDerived()` already sees the seeded world — otherwise the first frame
        // renders the pre-seed state and a headless screenshot catches it.
        DebugSeeding.applyLaunchSeeding(context: container.mainContext)
        let folders = DebugProfiles.folders()
        let storageMode = DebugBackup.storageMode ?? mode
        #else
        let folders = ProfileFolders.standard
        let storageMode = mode
        #endif

        let profiles = Profiles(
            own: .own(container: container, storageMode: storageMode, iCloud: iCloud,
                      clock: clock, settings: settings,
                      personal: PersonalSettings(), reminders: ReminderPlanner(),
                      unsavedSessions: .standard),
            folders: folders, clock: clock, settings: settings)
        #if DEBUG
        DebugProfiles.saveOnSwitch(profiles)
        DebugProfiles.leaveUnsaved(profiles)
        whatsNew.follow(.processInfo)
        #endif

        _clock = State(initialValue: clock)
        _settings = State(initialValue: settings)
        _profiles = State(initialValue: profiles)
        _whatsNew = State(initialValue: whatsNew)
    }

    var body: some Scene {
        WindowGroup {
            Group {
                // Everything a screen reads that belongs to ONE person is attached by
                // `world(of:)`, inside this group. What is below the group belongs to the
                // device, and to the whole run of the app.
                #if DEBUG
                if let phase = RunnerCuePreviewPhase.requested {
                    DebugRunnerPreview(
                        phase: phase,
                        timerOnly: ProcessInfo.processInfo.arguments.contains("-previewRunnerTimer"),
                        paused: ProcessInfo.processInfo.arguments.contains("-previewRunnerPaused"))
                } else if showSummaryPreview {
                    DebugSummaryPreview { showSummaryPreview = false }
                        .world(of: profiles.own)
                } else if ProcessInfo.processInfo.arguments.contains("-previewGauge") {
                    // The live gauge (Today's gauge button), opened directly and already
                    // reading — screenshots (simctl can't tap, and a gauge at 0.0 kg says
                    // nothing). Connecting is enough: the screen starts reading itself.
                    NavigationStack { GaugeView() }
                        .task { device.connect() }
                        .world(of: profiles.own)
                } else if ProcessInfo.processInfo.arguments.contains("-previewMaxMeasure") {
                    // The max visit, opened bare. It connects and reads on its own — which
                    // is the thing being shown.
                    MaxMeasureView(grip: GripSpec(),
                                   initialSide: ProcessInfo.processInfo.arguments.contains("-previewMaxBoth") ? .both : .left) { _ in nil }
                        .world(of: profiles.own)
                } else {
                    AppRootView()
                }
                #else
                AppRootView()
                #endif
            }
                .environment(clock)
                .environment(settings)
                .environment(\.weightUnit, settings.weightUnit)
                .environment(profiles)
                .environment(device)
                .environment(appDelegate.reminderTaps)
                .environment(whatsNew)
                // History-scaling work waits for the first frame — see
                // `TemplateStore.runLaunchMaintenance`. Nothing in `init` above may
                // grow with the number of sessions ever logged.
                // Yours only: every other store was written by a build that needs none.
                .task { profiles.own.templates.runLaunchMaintenance() }
                #if DEBUG
                .onAppear { DebugInteractionDump.scheduleIfRequested() }
                .task { await DebugProfiles.remindIfRequested() }
                .task {
                    // Rewrites the report Settings › About › Diagnostics copies to
                    // Documents/diagnostics.txt every two seconds, so an on-device issue
                    // can be read without a hand on the screen: a simulator's container,
                    // or a device via `xcrun devicectl device copy from --device <udid>
                    // --domain-type appDataContainer --domain-identifier run.nuri.doigt
                    // --source Documents/diagnostics.txt --destination <file>`. The
                    // trace's last-draw decision rides along. DEBUG only.
                    guard let docs = FileManager.default.urls(for: .documentDirectory,
                                                              in: .userDomainMask).first
                    else { return }
                    while !Task.isCancelled {
                        // The display environment first: it explains a trace that steps at
                        // the packet rate (Reduce Motion) or a screen capped at 60 Hz.
                        let env = "Env: reduceMotion=\(UIAccessibility.isReduceMotionEnabled)"
                            + " reduceTransparency=\(UIAccessibility.isReduceTransparencyEnabled)"
                            + " lowPower=\(ProcessInfo.processInfo.isLowPowerModeEnabled)"
                            + " maxFPS=\(Self.maximumFramesPerSecond)"
                            + "\n" + device.playbackReport
                        let report = env + "\n\n" + DiagnosticReport.text(from: device.diagnosticEntries)
                            + "\n\nLast trace draw: " + TraceDrawProbe.shared.line
                            + "\n\n" + device.pipelineDiagnostics.report
                        try? report.write(to: docs.appendingPathComponent("diagnostics.txt"),
                                          atomically: true, encoding: .utf8)
                        if TraceDrawProbe.logsHead {
                            try? TraceDrawProbe.shared.headRows.write(
                                to: docs.appendingPathComponent("tracehead.csv"),
                                atomically: true, encoding: .utf8)
                        }
                        try? await Task.sleep(for: .seconds(2))
                    }
                }
                #endif
                .onChange(of: scenePhase) { _, phase in
                    device.recordScenePhase(String(describing: phase))
                    switch phase {
                    case .active:
                        // Cancel the grace FIRST, before anything slower: coming back
                        // inside the window is its whole point.
                        device.cancelBackgroundGrace()
                        // The clock is refreshed HERE, not inside the store: a device
                        // asleep across midnight may not deliver significantTimeChange
                        // until active, and the store only reacts to the clock.
                        clock.refresh()
                        profiles.refreshIfDayChanged()
                        // Re-read the battery on every return, or the chip shows the
                        // level from whenever the gauge first connected.
                        if device.state.isConnected { device.readBattery() }
                    case .background:
                        // THE BATTERY RULE (Nuri, 2026-08-03): leaving the app must not
                        // leave the gauge burning. The Progressor only self-sleeps ten
                        // minutes AFTER a disconnect — connected-but-idle it stays awake
                        // indefinitely. Background is where this belongs because it also
                        // covers "completely closed": a suspended process gets no
                        // termination callback.
                        //
                        // Disconnect, NOT the sleep opcode: sleep powers the device off
                        // and costs a physical button press to wake — the wrong price for
                        // a 30-second app switch. A streaming session keeps the link.
                        //
                        // **SCHEDULED, NOT IMMEDIATE**: a 45 s grace, not weakening the
                        // rule — see `DeviceStore.beginBackgroundGrace`.
                        device.beginBackgroundGrace()
                    default:
                        break
                    }
                }
        }
    }

    #if DEBUG
    /// The diagnostics' refresh-rate line, from the scene's own screen — not
    /// `UIScreen.main`, which is deprecated and on an iPhone Duo is not even the display
    /// the app is on.
    @MainActor
    private static var maximumFramesPerSecond: Int {
        UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .first?.screen.maximumFramesPerSecond ?? 0
    }
    #endif
}
