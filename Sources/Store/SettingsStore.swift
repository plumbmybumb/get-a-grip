// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation
import Observation

/// The handful of preferences that are not part of a routine.
///
/// Backed by App Group `UserDefaults`, NOT SwiftData: a CloudKit-synced singleton entity
/// means duplicate-row headaches (every device creates "the" settings row), and a future
/// widget needs to read these without a store.
///
/// Everything in here is DEVICE-LOCAL by construction, and shared by everybody who uses
/// the device: its speaker, its gauge, its units. What belongs to one person is in
/// `PersonalSettings`.
@Observable @MainActor
final class SettingsStore {
    /// `.standard` only if the entitlement is broken. Note that
    /// `UserDefaults(suiteName:)` does NOT return nil in that case — it silently falls
    /// back to an unshared container — so this optional only guards a malformed name.
    private let store: UserDefaults

    /// One-shot: the contextual permission ask happens on the first Save with reminders
    /// on, once. Never at launch, and never gating anything.
    var didAskNotificationPermission: Bool {
        didSet { store.set(didAskNotificationPermission, forKey: "didAskNotificationPermission") }
    }

    var weightUnit: WeightUnit {
        didSet { store.set(weightUnit.rawValue, forKey: "weightUnit") }
    }

    /// Whether THIS device schedules the routine reminders. Device-local: the routines
    /// sync, so otherwise every device would fire the same reminder at once. Phone on,
    /// iPad off by default (injected by the app). Off clears this device's pending
    /// reminders and asks for no permission.
    var remindsOnThisDevice: Bool {
        didSet { store.set(remindsOnThisDevice, forKey: "remindsOnThisDevice") }
    }

    /// One-shot, like the notification ask: the note Frez asks to be shown the first time
    /// the Dyno is selected has been read on this device. Never shown again after Next,
    /// and never shown at all for any other gauge.
    var frezIntroSeen: Bool {
        didSet { store.set(frezIntroSeen, forKey: "frezIntroSeen") }
    }

    /// The App Store rating prompt has been requested once on this device. Persisted, so
    /// the ask never repeats here — see `ReviewRequestPolicy`.
    var reviewRequested: Bool {
        didSet { store.set(reviewRequested, forKey: "reviewRequested") }
    }

    /// Whether the cue tones play at all on THIS device. Off leaves every vibration in place:
    /// that is `sessionVibrationEnabled`. Device-local like `remindsOnThisDevice`, because it
    /// describes this phone's speaker, not a routine.
    var cueSoundEnabled: Bool {
        didSet { store.set(cueSoundEnabled, forKey: CueSoundLevel.enabledKey) }
    }

    /// The cues' own level, 0…1, multiplied into every tone. They ride the MEDIA output so
    /// a muted phone still hears them, which means the volume keys also move whatever the
    /// climber is watching; this level moves the cues alone.
    var cueVolume: Double {
        didSet { store.set(cueVolume, forKey: CueSoundLevel.volumeKey) }
    }

    /// Whether a session vibrates on THIS device: a workout, a max test, a critical force
    /// test. A button still answers its own tap. See `SessionVibration`.
    var sessionVibrationEnabled: Bool {
        didSet { store.set(sessionVibrationEnabled, forKey: SessionVibration.enabledKey) }
    }

    /// `remindersDefault` is what an untouched device does — see `remindsOnThisDevice`.
    init(defaults: UserDefaults? = nil, remindersDefault: Bool = true) {
        let s = defaults ?? AppGroup.defaults ?? .standard
        self.store = s
        weightUnit = WeightUnit(rawValue: s.string(forKey: "weightUnit") ?? "") ?? .kg
        remindsOnThisDevice = s.object(forKey: "remindsOnThisDevice") as? Bool ?? remindersDefault
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-previewWeightLb") { weightUnit = .lb }
        #endif
        // `bool(forKey:)` is false for an absent key: a fresh install has not asked.
        didAskNotificationPermission = s.bool(forKey: "didAskNotificationPermission")
        frezIntroSeen = s.bool(forKey: "frezIntroSeen")
        reviewRequested = s.bool(forKey: "reviewRequested")
        let level = CueSoundLevel.read(from: s)
        cueSoundEnabled = level.enabled
        cueVolume = level.volume
        sessionVibrationEnabled = SessionVibration.isOn(in: s)
    }
}

/// The cue level as the PLAYER reads it: straight from the defaults `SettingsStore` writes,
/// so `CuePlayer` — built by sessions that never see the store — needs no plumbing, and a
/// level changed in Settings is the level the next tone uses.
struct CueSoundLevel: Equatable, Sendable {
    static let enabledKey = "cueSoundEnabled"
    static let volumeKey = "cueVolume"

    var enabled: Bool
    /// 0…1. A missing or non-finite value reads as full level, the shipping default.
    var volume: Double

    /// What every tone sample is multiplied by: 0 when off.
    var gain: Float { enabled ? Float(volume) : 0 }

    static func read(from defaults: UserDefaults) -> CueSoundLevel {
        let enabled = defaults.object(forKey: enabledKey) as? Bool ?? true
        let raw = defaults.object(forKey: volumeKey) as? Double ?? 1
        return CueSoundLevel(enabled: enabled, volume: raw.isFinite ? min(max(raw, 0), 1) : 1)
    }
}
