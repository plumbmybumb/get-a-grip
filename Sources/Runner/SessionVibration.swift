// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import CoreHaptics
import SwiftUI

/// Settings' Vibration switch, as everything a session feels like reads it: `CuePlayer` at
/// every cue, and the session screens through `sessionFeedback`. Straight from the defaults
/// `SettingsStore` writes, like `CueSoundLevel`, so a session needs no plumbing.
enum SessionVibration {
    static let enabledKey = "sessionVibrationEnabled"

    static func isOn(in defaults: UserDefaults) -> Bool {
        defaults.object(forKey: enabledKey) as? Bool ?? true
    }

    /// False on every iPad and Simulator, where there is nothing for the switch to silence.
    static let hasMotor = CHHapticEngine.capabilitiesForHardware().supportsHaptics
}

extension View {
    /// A beat of the SESSION, silenced by Settings' Vibration switch. A control answering
    /// its own tap stays on `.sensoryFeedback`, which the switch leaves alone.
    func sessionFeedback(_ feedback: SensoryFeedback, trigger: some Equatable) -> some View {
        sensoryFeedback(trigger: trigger) { _, _ in
            SessionVibration.isOn(in: AppGroup.defaults ?? .standard) ? feedback : nil
        }
    }
}
