// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Observation
import UIKit
import UserNotifications

/// The app delegate answers the two questions SwiftUI has no way to ask: which way up the
/// screen may be, and whether it was a reminder that opened the app. Everything else the
/// app does still lives in the SwiftUI `App`.
final class DoigtAppDelegate: NSObject, UIApplicationDelegate {
    let reminderTaps = ReminderTaps()

    /// The notification center's delegate has to be in place before this returns, or the
    /// tap that launched the app is lost.
    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        return true
    }

    func application(_ application: UIApplication,
                     supportedInterfaceOrientationsFor window: UIWindow?) -> UIInterfaceOrientationMask {
        RunnerOrientation.supportedOrientations(isPad: UIDevice.current.userInterfaceIdiom == .pad)
    }
}

/// `willPresent` is NOT implemented, which keeps the system's own answer: a reminder that
/// comes due with the app open stays silent, because you are already here.
extension DoigtAppDelegate: UNUserNotificationCenterDelegate {
    /// Nonisolated, and only the identifier crosses to the main actor: the response is not
    /// Sendable, and nothing promises which thread this arrives on.
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
                                            didReceive response: UNNotificationResponse,
                                            withCompletionHandler completionHandler: @escaping () -> Void) {
        if response.actionIdentifier == UNNotificationDefaultActionIdentifier {
            let identifier = response.notification.request.identifier
            Task { @MainActor in reminderTaps.opened(notification: identifier) }
        }
        completionHandler()
    }
}

/// A reminder tap, HELD rather than acted on. The reminders are yours, so what it asks for
/// is your profile — but changing profile rebuilds the tabs, and under a running session or
/// a max test that would throw the pulls away. Claim it only once nothing is presented.
@Observable @MainActor
final class ReminderTaps {
    private(set) var isPending = false

    func opened(notification identifier: String) {
        guard identifier.hasPrefix(ReminderPlanner.identifierPrefix) else { return }
        isPending = true
    }

    func claim() -> Bool {
        defer { isPending = false }
        return isPending
    }
}
