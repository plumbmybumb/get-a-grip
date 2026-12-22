// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

#if DEBUG
import Foundation

/// What a headless run cannot reach: the file picker, iCloud, and a phone that dies halfway.
@MainActor
enum DebugBackup {
    /// `-importBackup <path>`: what the file picker would have answered.
    static var file: URL? { value(after: "-importBackup").map { URL(filePath: $0) } }

    /// `-storageMode cloud|isolated`: your database, as if it had been opened that way.
    static var storageMode: StorageMode? {
        switch value(after: "-storageMode") {
        case "cloud": .cloud
        case "isolated": .isolated
        default: nil
        }
    }

    /// A build without the iCloud entitlement may not even ask.
    static func arrival() -> ICloudArrival {
        storageMode == nil ? ICloudArrival()
            : ICloudArrival(defaults: UserDefaults(suiteName: "DebugBackup"), findsNoAccount: { false })
    }

    /// `-killDuringImport <ms>`: the process is gone that long after an import began to write.
    static func killIfRequested() {
        guard let delay = value(after: "-killDuringImport").flatMap(UInt32.init) else { return }
        Thread.detachNewThread {
            usleep(delay * 1000)
            kill(getpid(), SIGKILL)
        }
    }

    private static func value(after argument: String) -> String? {
        let arguments = ProcessInfo.processInfo.arguments
        guard let at = arguments.firstIndex(of: argument), at + 1 < arguments.count else { return nil }
        return arguments[at + 1]
    }
}
#endif
