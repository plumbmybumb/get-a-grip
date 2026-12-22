// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation
import Observation

/// What an update brought, told once to somebody who had an earlier version on this device.
///
/// One for the whole run, above every profile and every screen, so nothing that rebuilds a
/// view can show it twice or lose it.
@Observable @MainActor
final class WhatsNew {
    /// The number of the news in `WhatsNewSheet`. Raised only by a release that has news,
    /// together with its rows: this is not the app's version.
    nonisolated static let current = 1

    /// Still to be shown on this device.
    private(set) var isDue: Bool
    var isUp = false

    @ObservationIgnored private let defaults: UserDefaults
    private static let shownKey = "whatsNew.shown"

    /// Made BEFORE the database is opened, because opening it creates the file that tells an
    /// update from a new install. The file is asked for only when no number is stored.
    init(defaults: UserDefaults? = nil, hadDatabase: () -> Bool) {
        let defaults = defaults ?? AppGroup.defaults ?? .standard
        self.defaults = defaults
        let shown = defaults.object(forKey: Self.shownKey) as? Int
        let hadDatabase = shown == nil && hadDatabase()
        isDue = Self.isDue(shown: shown, hadDatabase: hadDatabase)
        // A new install has nothing to catch up on, and is noted now: were its first launch
        // to end early, the next one would find a database and take it for an update.
        if shown == nil, !hadDatabase { defaults.set(Self.current, forKey: Self.shownKey) }
    }

    /// No released version before this one stored a number, so a database that was already
    /// there is what says somebody updated.
    nonisolated static func isDue(shown: Int?, hadDatabase: Bool) -> Bool {
        guard let shown else { return hadDatabase }
        return shown < current
    }

    /// Seen as soon as it is on screen, however it is then closed.
    func appeared() {
        isDue = false
        defaults.set(Self.current, forKey: Self.shownKey)
    }

    #if DEBUG
    /// Never over a seeded, previewed or mocked run, nor in the app the unit tests run in.
    /// `-whatsNew` shows it in any of them, whatever this device has seen.
    func follow(_ launch: ProcessInfo) {
        isDue = Self.isDue(isDue, arguments: launch.arguments,
                           underTest: launch.environment["XCTestConfigurationFilePath"] != nil)
    }

    nonisolated static func isDue(_ isDue: Bool, arguments: [String], underTest: Bool) -> Bool {
        if arguments.contains("-whatsNew") { return true }
        return isDue && !underTest
            && !arguments.contains { $0.hasPrefix("-seed") || $0.hasPrefix("-preview") || $0.hasPrefix("-mock") }
    }
    #endif
}
