// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.runner

import android.content.Context
import android.os.Vibrator
import android.os.VibratorManager

/// Settings' Vibration switch, as everything a session feels like reads it: `CuePlayer` at
/// every cue, and the two beats the max and critical force screens play themselves. A control
/// answering its own tap never asks here. The process-wide holder `CueSoundLevel` is:
/// `SettingsStore` writes it at load and on every change.
object SessionVibration {
    @Volatile var enabled: Boolean = true

    /// Null on a device with no vibrator (the normal emulator state), where there is nothing
    /// for the switch to silence.
    fun motor(context: Context): Vibrator? = runCatching {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator?.takeIf { it.hasVibrator() }
    }.getOrNull()
}
