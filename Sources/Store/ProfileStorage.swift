// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation
import SwiftData

/// The ONE place a person's database is opened: yours, or an extra profile's.
enum ProfileStorage {
    static var schema: Schema {
        Schema([SessionTemplate.self, WorkoutLog.self, MaxRecord.self, CriticalForceRecord.self])
    }

    /// CloudKit-backed store in the App Group, with a deliberate local-only fallback:
    /// ad-hoc-signed simulator builds strip the iCloud entitlements, so the CloudKit
    /// configuration throws there — the app must still work fully offline (sync is a
    /// bonus, never a requirement).
    static func openOwn(
        _ configurations: [(configuration: ModelConfiguration, mode: StorageMode)] = ownConfigurations()
    ) -> (ModelContainer, StorageMode) {
        var failure: (any Error)?
        for (configuration, mode) in configurations {
            do {
                return (try ModelContainer(for: schema, configurations: [configuration]), mode)
            } catch {
                failure = error
            }
        }
        fatalError("Could not create ModelContainer: \(String(describing: failure))")
    }

    /// Where yours is looked for, in the order it is tried. The store name "Doigt" is
    /// frozen: changing it points the app at a different file and every routine appears to
    /// have vanished.
    static func ownConfigurations() -> [(configuration: ModelConfiguration, mode: StorageMode)] {
        let schema = schema
        return [
            (ModelConfiguration("Doigt", schema: schema,
                                groupContainer: .identifier(AppGroup.id),
                                cloudKitDatabase: .private(AppGroup.cloudContainer)), .cloud),
            (ModelConfiguration("Doigt", schema: schema,
                                groupContainer: .identifier(AppGroup.id),
                                cloudKitDatabase: .none), .localOnly),
            // Last resort: default location, no App Group (a build with BOTH entitlements
            // stripped). This is a DIFFERENT store file — routines saved to the group
            // container are not in it, so an existing user would open the app to no
            // routines at all. It must never pass silently: `.isolated` drives a warning
            // row in Settings › About.
            (ModelConfiguration("Doigt", schema: schema, cloudKitDatabase: .none), .isolated),
        ]
    }

    /// Whether yours was already there. A look at the disk: nothing is opened or created.
    static func exists(_ configurations: [(configuration: ModelConfiguration, mode: StorageMode)]) -> Bool {
        Set(configurations.map(\.configuration.url.path)).contains { FileManager.default.fileExists(atPath: $0) }
    }

    /// An extra profile's database, in its own folder. Throws rather than falling back:
    /// opening some other file in its place would show an empty history as if it were theirs.
    static func openExtra(in folder: URL) throws -> ModelContainer {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return try ModelContainer(for: schema, configurations: [extraConfiguration(in: folder)])
    }

    /// **`.none` is spelled out, and must stay so.** SwiftData's default is `.automatic`,
    /// which takes the first iCloud container in the entitlements: YOURS. A friend's
    /// sessions would sync into your account and onto your other devices.
    static func extraConfiguration(in folder: URL) -> ModelConfiguration {
        ModelConfiguration("Doigt", schema: schema,
                           url: folder.appending(path: "Doigt.store"),
                           cloudKitDatabase: .none)
    }
}
