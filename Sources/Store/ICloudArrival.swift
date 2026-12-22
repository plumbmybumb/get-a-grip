// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import CloudKit
import CoreData
import Foundation

/// Whether iCloud has brought this device your training once.
///
/// Before it has, a backup would be compared with a history that is still on its way, and
/// every session in both would be here twice. Yours only: no other database syncs.
///
/// **Made before the database is opened**, or the first arrival can come and go unheard. It
/// is remembered on the device, because a later launch may have nothing left to bring.
@MainActor
final class ICloudArrival {
    static let limit: Duration = .seconds(30)
    private static let key = "iCloudHasArrived"

    private let defaults: UserDefaults
    private let findsNoAccount: @MainActor () async -> Bool
    private var hasNoAccount = false
    private var listener: (any NSObjectProtocol)?

    private(set) var hasArrived: Bool

    init(defaults: UserDefaults? = nil,
         findsNoAccount: @escaping @MainActor () async -> Bool = ICloudArrival.findsNoAccount) {
        let defaults = defaults ?? AppGroup.defaults ?? .standard
        self.defaults = defaults
        self.findsNoAccount = findsNoAccount
        hasArrived = defaults.bool(forKey: Self.key)
        guard !hasArrived else { return }
        listener = NotificationCenter.default.addObserver(
            forName: NSPersistentCloudKitContainer.eventChangedNotification, object: nil, queue: nil
        ) { [weak self] notification in
            let key = NSPersistentCloudKitContainer.eventNotificationUserInfoKey
            guard let event = notification.userInfo?[key] as? NSPersistentCloudKitContainer.Event,
                  event.type == .import, event.endDate != nil, event.succeeded else { return }
            Task { @MainActor in self?.arrived() }
        }
    }

    isolated deinit { stopListening() }

    private func arrived() {
        hasArrived = true
        defaults.set(true, forKey: Self.key)
        stopListening()
    }

    private func stopListening() {
        if let listener { NotificationCenter.default.removeObserver(listener) }
        listener = nil
    }

    /// Whether a backup can be compared at once with a database opened this way.
    func isSettled(for mode: StorageMode) -> Bool { mode != .cloud || hasArrived }

    /// True once iCloud has arrived, or cannot because nobody is signed in. False when it has
    /// not within `limit`, or the wait was cancelled.
    func arrives(within limit: Duration = ICloudArrival.limit) async -> Bool {
        let deadline = ContinuousClock.now + limit
        // Beside the wait rather than in front of it: the answer can be slow too.
        hasNoAccount = false
        let asking = Task { hasNoAccount = await findsNoAccount() }
        defer { asking.cancel() }
        while !hasArrived, !hasNoAccount {
            guard ContinuousClock.now < deadline, !Task.isCancelled else { return false }
            try? await Task.sleep(for: .milliseconds(100))
        }
        return !Task.isCancelled
    }

    /// Whether what is stored in a database opened this way goes on to other devices.
    func takesOn(from mode: StorageMode) async -> Bool {
        guard mode == .cloud else { return false }
        return await !findsNoAccount()
    }

    /// Not signed in, or not allowed to be. Anything else may still bring something.
    static func findsNoAccount() async -> Bool {
        let status = try? await CKContainer(identifier: AppGroup.cloudContainer).accountStatus()
        return status == .noAccount || status == .restricted
    }
}
