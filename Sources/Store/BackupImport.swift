// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation
import Observation
import UIKit

/// One backup on its way in, from the picked file to the last word about it.
///
/// Its work belongs to it and not to the sheet that shows it: once confirmed, an import runs
/// to its end whatever becomes of the screen, and always into whoever it was confirmed for.
@Observable @MainActor
final class BackupImport: Identifiable {
    enum Step: Equatable {
        case reading, ready, waiting, writing
        case done(BackupTransfer.Outcome)
        case refused(BackupProblem)
    }

    private(set) var step = Step.reading
    private(set) var backup: BackupTransfer.Checked?
    /// Why the last try stored nothing, while another one may.
    private(set) var problem: BackupProblem?
    /// Who receives it; nil while there is nobody else it could be.
    let receiver: String?
    /// You, and you never gave yourself a name to put in a sentence.
    let isYours: Bool
    /// iCloud takes it on from here. Known a moment after the sheet is up.
    private(set) var isSynced = false

    @ObservationIgnored private let profile: Profile
    @ObservationIgnored private let limit: Duration
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var assertion = UIBackgroundTaskIdentifier.invalid

    init(_ picked: URL, into profile: Profile, named receiver: String?, isYours: Bool = false,
         limit: Duration = ICloudArrival.limit) {
        self.profile = profile
        self.receiver = receiver
        self.isYours = isYours
        self.limit = limit
        if let iCloud = profile.iCloud {
            Task { isSynced = await iCloud.takesOn(from: profile.templates.storageMode) }
        }
        task = Task {
            do {
                let backup = try await BackupTransfer.check(picked, for: profile.container)
                guard !Task.isCancelled else { return backup.discard() }
                self.backup = backup
                step = .ready
            } catch {
                step = .refused(BackupProblem(error))
            }
        }
    }

    /// New routines whose reminders were on where they came from, and are off now. Only
    /// yours can be turned back on, so nobody else is told.
    var hasSilencedReminders: Bool {
        guard profile.id == .own, case .done(let outcome) = step else { return false }
        return outcome.silenced > 0
    }

    /// The confirm button.
    func confirm() {
        guard step == .ready, let backup else { return }
        problem = nil
        let pending = profile.pendingICloud
        step = pending == nil ? .writing : .waiting
        task = Task {
            if let pending {
                let hasArrived = await pending.arrives(within: limit)
                guard !Task.isCancelled else { return }
                guard hasArrived else {
                    problem = .iCloudNotFinished
                    step = .ready
                    return
                }
                step = .writing
            }
            await write(backup)
        }
    }

    /// The sheet is going. Nothing happens to an import that has begun to write.
    func close() {
        guard step != .writing else { return }
        task?.cancel()
        backup?.discard()
    }

    private func write(_ backup: BackupTransfer.Checked) async {
        // Leaving the app must not freeze it in the middle of a save.
        assertion = UIApplication.shared.beginBackgroundTask(withName: "backup-import") { [weak self] in
            self?.endAssertion()
        }
        defer { endAssertion() }
        #if DEBUG
        DebugBackup.killIfRequested()
        #endif
        do {
            let outcome = try await BackupTransfer.store(backup, in: profile.container)
            if profile.personal.bodyWeightKg == nil, let kg = backup.header.bodyMassKg {
                profile.personal.bodyWeightKg = kg
            }
            profile.templates.readImported()
            backup.discard()
            step = .done(outcome)
        } catch {
            let problem = BackupProblem(error)
            if problem == .couldNotSave {
                self.problem = problem
                step = .ready
            } else {
                backup.discard()
                step = .refused(problem)
            }
        }
    }

    private func endAssertion() {
        guard assertion != .invalid else { return }
        UIApplication.shared.endBackgroundTask(assertion)
        assertion = .invalid
    }
}
