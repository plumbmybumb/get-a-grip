// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// The training of whoever is on screen as a file: out through the share sheet, in through
/// the file picker.
struct BackupCard: View {
    @Environment(Profiles.self) private var profiles
    @Environment(\.extraName) private var extraName

    @State private var sharing: URL?
    @State private var isPicking = false
    @State private var incoming: BackupImport?
    @State private var notice: Notice?

    private struct Notice {
        let title: String
        let message: String
        /// Shared once it has been read.
        var file: URL?
    }

    var body: some View {
        MaterialCard(surface: .flat) {
            VStack(alignment: .leading, spacing: 10) {
                CapsLabel(extraName ?? String(localized: "Your data"))
                row(String(localized: "Export a backup"), systemImage: "square.and.arrow.up",
                    isBusy: profiles.isExporting) { export() }
                    .background { ShareSheet(file: $sharing) }
                    .accessibilityIdentifier("backup.export")
                row(String(localized: "Import a backup"), systemImage: "square.and.arrow.down") { pick() }
                    .accessibilityIdentifier("backup.import")
            }
            .fixedSize(horizontal: false, vertical: true)
        }
        // Any file: what another phone or a chat app calls a backup is not for us to guess,
        // and the first line says what it is.
        .fileImporter(isPresented: $isPicking, allowedContentTypes: [.data]) { picked in
            switch picked {
            case .success(let file): read(file)
            case .failure: refuse(.couldNotRead)
            }
        }
        .sheet(item: $incoming) { backup in
            BackupImportSheet(backup: backup) { incoming = nil }
        }
        .alert(notice?.title ?? "", isPresented: Binding(get: { notice != nil },
                                                         set: { if !$0 { closeNotice() } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(notice?.message ?? "")
        }
    }

    private func row(_ title: String, systemImage: String, isBusy: Bool = false,
                     action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label {
                Text(title)
            } icon: {
                Image(systemName: systemImage)
                    .opacity(isBusy ? 0 : 1)
                    .overlay { if isBusy { ProgressView().controlSize(.small) } }
            }
            .font(.system(.footnote, weight: .semibold))
            .foregroundStyle(Accent.graphite)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressFeedbackButtonStyle(scales: false))
        .disabled(isBusy)
        .accessibilityValue(isBusy ? Text("Preparing export…") : Text(verbatim: ""))
    }

    // MARK: - Out

    private func export() {
        let profile = profiles.active
        guard profile.templates.storageMode != .isolated else {
            notice = Notice(title: String(localized: "Couldn't share"), message: BackupProblem.noSharedStorage.message)
            return
        }
        let header = BackupHeader(exportedAt: .now, profileName: profiles.person(profile.id)?.givenName,
                                  bodyMassKg: profile.personal.bodyWeightKg)
        // The day it is here; the style's own default is Greenwich's.
        let day = header.exportedAt.formatted(Date.ISO8601FormatStyle(timeZone: .current).year().month().day())
        let name = ExportFileName.name("get-a-grip-backup-\(day).\(BackupFormat.fileExtension)", for: extraName)
        profiles.isExporting = true
        Task {
            defer { profiles.isExporting = false }
            do {
                let export = try await BackupTransfer.export(profile.container, header: header, named: name)
                if export.leftOut == 0 {
                    sharing = export.file
                } else {
                    notice = Notice(title: String(localized: "Export a backup"),
                                    message: String(localized: "Skipped: \(export.leftOut)"), file: export.file)
                }
            } catch {
                notice = Notice(title: String(localized: "Couldn't share"), message: error.localizedDescription)
            }
        }
    }

    /// Told more than once by one closing alert.
    private func closeNotice() {
        guard let closed = notice else { return }
        notice = nil
        sharing = closed.file
    }

    // MARK: - In

    private func pick() {
        guard profiles.active.templates.storageMode != .isolated else { return refuse(.noSharedStorage) }
        #if DEBUG
        if let file = DebugBackup.file { return read(file) }
        #endif
        isPicking = true
    }

    private func read(_ file: URL) {
        let profile = profiles.active
        let person = profiles.person(profile.id)
        incoming = BackupImport(file, into: profile, named: profiles.people.count > 1 ? person?.name : nil,
                                isYours: profile === profiles.own && person?.givenName == nil)
    }

    private func refuse(_ problem: BackupProblem) {
        notice = Notice(title: String(localized: "Couldn't import"), message: problem.message)
    }
}

/// The system's own share sheet, for a file there is only after the tap: `ShareLink` has to be
/// given its item before one.
private struct ShareSheet: UIViewControllerRepresentable {
    @Binding var file: URL?

    func makeUIViewController(context: Context) -> UIViewController {
        let host = UIViewController()
        host.view.isUserInteractionEnabled = false
        return host
    }

    func updateUIViewController(_ host: UIViewController, context: Context) {
        guard context.coordinator.file != file else { return }
        context.coordinator.file = file
        guard let file else { return }
        let sheet = UIActivityViewController(activityItems: [file], applicationActivities: nil)
        sheet.popoverPresentationController?.sourceView = host.view
        sheet.completionWithItemsHandler = { _, _, _, _ in self.file = nil }
        Task {
            // The alert in front of it may still be on its way out.
            while host.presentedViewController != nil { try? await Task.sleep(for: .milliseconds(50)) }
            host.present(sheet, animated: true)
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    final class Coordinator { var file: URL? }
}
