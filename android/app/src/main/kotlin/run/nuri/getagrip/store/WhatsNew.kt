// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.store

import android.content.Intent
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import run.nuri.getagrip.BuildConfig

/// What an update brought, told once to somebody who had an earlier version on this device.
///
/// One for the PROCESS, above every person and every Activity, so a rotation or a change of
/// person can neither show it twice nor lose it. iOS: `Store/WhatsNew.swift`.
@Stable
class WhatsNew(private val settings: SettingsStore) {
    /// Still to be shown on this device.
    var isDue: Boolean by mutableStateOf(false)
        private set

    var isUp: Boolean by mutableStateOf(false)
        private set

    /// Called BEFORE your database is opened, because opening it creates the file that tells
    /// an update from a new install. The file is asked for only when no number is stored.
    fun decide(hadDatabase: () -> Boolean) {
        val shown = settings.whatsNewShown
        val had = shown == null && hadDatabase()
        isDue = isDue(shown, had)
        // A new install has nothing to catch up on, and is noted now: were its first launch
        // to end early, the next one would find a database and take it for an update.
        if (shown == null && !had) settings.setWhatsNewShownNow(CURRENT)
    }

    fun show() {
        isUp = true
    }

    /// Seen as soon as it is on screen, however it is then closed.
    fun appeared() {
        isDue = false
        settings.setWhatsNewShown(CURRENT)
    }

    fun close() {
        isUp = false
    }

    /// DEBUG: never over a seeded, previewed or mocked run. `--ez whatsNew true` shows it in
    /// any of them, whatever this device has seen.
    fun follow(intent: Intent?) {
        if (!BuildConfig.DEBUG || intent == null) return
        val asked = intent.extras?.keySet().orEmpty().filter { intent.getBooleanExtra(it, false) }
        isDue = isDue(isDue, asked)
    }

    companion object {
        /// The number of the news in `WhatsNewSheet`. Raised only by a release that has news,
        /// together with its rows: this is not the app's version.
        const val CURRENT = 1

        /// No released version before this one stored a number, so a database that was already
        /// there is what says somebody updated.
        fun isDue(shown: Int?, hadDatabase: Boolean): Boolean =
            if (shown == null) hadDatabase else shown < CURRENT

        fun isDue(isDue: Boolean, debugExtras: Collection<String>): Boolean =
            "whatsNew" in debugExtras || isDue && debugExtras.none {
                it.startsWith("seed") || it.startsWith("preview") || it.startsWith("mock")
            }
    }
}

/// Null where nobody provides one: a preview, or a test of one screen.
val LocalWhatsNew: ProvidableCompositionLocal<WhatsNew?> = staticCompositionLocalOf { null }
