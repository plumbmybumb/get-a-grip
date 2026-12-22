// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation
import Observation

/// The preferences that belong to one PERSON rather than to the device: body weight, the
/// routine they last started, the routine they were in the middle of building.
///
/// Yours live where they always did, under the same App Group keys. An extra profile's
/// live in a small file in its own folder, so deleting the folder deletes them too.
///
/// DEVICE-LOCAL, and two values depend on it: a synced "the routine I last started" is the
/// classic second-device bug.
@Observable @MainActor
final class PersonalSettings {
    /// NEVER rename: these are the keys already on people's phones.
    enum Key {
        static let lastStartedRoutineID = "lastStartedRoutineID"
        static let lastStartedDayRaw = "lastStartedDayRaw"
        static let draftStash = "draftStash"
        static let bodyWeightKg = "bodyWeightKg"
    }

    @ObservationIgnored private let storage: any PersonalStorage

    /// Rung 2 of Today's selection rule: the routine started today on THIS device.
    /// Stored as a String because `UserDefaults` has no UUID type.
    var lastStartedRoutineID: UUID? {
        didSet { storage.set(lastStartedRoutineID?.uuidString, forKey: Key.lastStartedRoutineID) }
    }

    /// `DayStamp.raw` of the day `lastStartedRoutineID` was written, so the suggestion
    /// expires with the day. 0 is 1970-01-01 — never today — so a fresh install has none.
    var lastStartedDayRaw: Int {
        didSet { storage.set(lastStartedDayRaw, forKey: Key.lastStartedDayRaw) }
    }

    /// A debounced rescue copy of an in-progress routine draft — create/first-run only,
    /// cleared on BOTH Save and Cancel. Restoring a stale draft into an EDIT could
    /// overwrite a CloudKit merge the user never saw.
    var draftStash: Data? {
        didSet { storage.set(draftStash, forKey: Key.draftStash) }
    }

    /// Body weight in kilograms, asked once, the first time a critical force test runs,
    /// and changed from then on only in Settings. It is what "% of body weight" divides
    /// by, the strongest published predictor of sport grade (Giles 2021). Every test
    /// freezes its own copy, so changing this later never rewrites an old result.
    /// Device-local like the rest of this store; the frozen copies are what sync.
    var bodyWeightKg: Double? {
        didSet { storage.set(bodyWeightKg, forKey: Key.bodyWeightKg) }
    }

    /// Yours. `.standard` only if the entitlement is broken — see `SettingsStore`.
    convenience init(defaults: UserDefaults? = nil) {
        self.init(storage: defaults ?? AppGroup.defaults ?? .standard)
    }

    /// An extra profile's, in its own folder.
    convenience init(file: URL) {
        self.init(storage: PersonalFile(url: file))
    }

    private init(storage: any PersonalStorage) {
        self.storage = storage
        lastStartedRoutineID = (storage.object(forKey: Key.lastStartedRoutineID) as? String)
            .flatMap(UUID.init(uuidString:))
        lastStartedDayRaw = storage.object(forKey: Key.lastStartedDayRaw) as? Int ?? 0
        draftStash = storage.object(forKey: Key.draftStash) as? Data
        bodyWeightKg = (storage.object(forKey: Key.bodyWeightKg) as? Double).flatMap { $0 > 0 ? $0 : nil }
    }
}

/// The two calls `PersonalSettings` makes. Setting nil removes the key.
private protocol PersonalStorage: AnyObject {
    func object(forKey key: String) -> Any?
    func set(_ value: Any?, forKey key: String)
}

extension UserDefaults: PersonalStorage {}

/// The same keys in a property list. Written whole and atomically on every change: four
/// small values that move when somebody types a weight, starts a routine or edits a draft.
private final class PersonalFile: PersonalStorage {
    private let url: URL
    private var values: [String: Any]

    init(url: URL) {
        self.url = url
        values = (try? Data(contentsOf: url)).flatMap {
            try? PropertyListSerialization.propertyList(from: $0, format: nil) as? [String: Any]
        } ?? [:]
    }

    func object(forKey key: String) -> Any? { values[key] }

    func set(_ value: Any?, forKey key: String) {
        values[key] = value
        guard let data = try? PropertyListSerialization.data(fromPropertyList: values,
                                                             format: .binary, options: 0)
        else { return }
        try? data.write(to: url, options: .atomic)
    }
}
