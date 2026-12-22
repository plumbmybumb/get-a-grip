// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftUI
import UIKit

/// What is in a backup and who is about to receive it, before anything is stored, and
/// afterwards what became of it.
struct BackupImportSheet: View {
    let backup: BackupImport
    var onClose: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        NavigationStack {
            ScrollView {
                content
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, Metrics.hPadding)
                    .padding(.vertical, 12)
                    .frame(maxWidth: Metrics.maxContentWidth)
                    .frame(maxWidth: .infinity)
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollEdgeEffectStyle(.soft, for: .bottom)
            .background { AppBackground() }
            .navigationTitle(String(localized: "Import a backup"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { closeButton }
            // In the safe area, out of the way of the home indicator — see `AnalysisExportSheet`.
            .safeAreaBar(edge: .bottom) { action }
            .animation(Motion.state(reduceMotion), value: backup.step)
        }
        // Half a screen of large text is all button, and the counts are what it asks about.
        .presentationDetents(typeSize.isAccessibilitySize ? [.large] : [.medium, .large])
        // From the confirm tap on, the way out is Cancel, and then there is none.
        .interactiveDismissDisabled(backup.step == .waiting || backup.step == .writing)
        .onDisappear { backup.close() }
        .onChange(of: backup.step) { _, _ in UIAccessibility.post(notification: .screenChanged, argument: nil) }
        .sensoryFeedback(.success, trigger: isDone) { _, isDone in isDone }
    }

    private var isDone: Bool { if case .done = backup.step { true } else { false } }

    @ToolbarContentBuilder
    private var closeButton: some ToolbarContent {
        switch backup.step {
        case .reading, .ready, .waiting:
            ToolbarItem(placement: .cancellationAction) { Button("Cancel", action: onClose) }
        case .writing:
            ToolbarItem(placement: .cancellationAction) { EmptyView() }
        case .done:
            ToolbarItem(placement: .confirmationAction) { Button("Done", action: onClose) }
        case .refused:
            ToolbarItem(placement: .confirmationAction) { Button("Close", action: onClose) }
        }
    }

    @ViewBuilder
    private var content: some View {
        if case .refused(let problem) = backup.step {
            MaterialCard(surface: .flat) {
                VStack(alignment: .leading, spacing: 6) {
                    title(String(localized: "Couldn't import"))
                    line(problem.message)
                }
            }
        } else if let file = backup.backup {
            MaterialCard(surface: .flat) {
                VStack(alignment: .leading, spacing: 6) {
                    title(name(of: file.header))
                    if case .done(let outcome) = backup.step {
                        counts(outcome.added)
                        if outcome.alreadyHere > 0 { line(String(localized: "Already here: \(outcome.alreadyHere)")) }
                    } else {
                        counts(file.counts)
                    }
                    if file.skipped > 0 { line(String(localized: "Skipped: \(file.skipped)")) }
                    if !isDone { warnings(file) }
                    if backup.hasSilencedReminders { line(String(localized: "Reminders are off for the new routines.")) }
                }
            }
        } else {
            ProgressView()
                .frame(maxWidth: .infinity)
                .padding(.top, 40)
        }
    }

    /// What to know before the confirm, each only where it is true.
    @ViewBuilder
    private func warnings(_ file: BackupTransfer.Checked) -> some View {
        if file.updates > 0 { line(String(localized: "Updates routines you have: \(file.updates)")) }
        if file.skippedFields > 0 {
            line(String(localized: "From a newer Get a Grip. Update the app first to keep everything."))
        }
        if backup.isSynced { line(String(localized: "iCloud brings this to your other devices. Import it here only.")) }
    }

    /// Without a name, a backup is known by its day.
    private func name(of header: BackupHeader) -> String {
        if let name = header.profileName { return String(localized: "Backup of \(name)") }
        return String(localized: "Backup from \(header.exportedAt.formatted(date: .long, time: .omitted))")
    }

    private func title(_ text: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            if isDone {
                Image(systemName: "checkmark").accessibilityLabel("Done")
            }
            Text(text).fixedSize(horizontal: false, vertical: true)
        }
        .font(.system(.title3, weight: .semibold))
        .foregroundStyle(Ink.primary)
        .accessibilityElement(children: .combine)
    }

    private func counts(_ counts: BackupCounts) -> some View {
        line(String(localized: "Routines: \(counts.routines) · Workouts: \(counts.workouts) · Maxes: \(counts.maxes) · Tests: \(counts.criticalForces)"))
            .accessibilityIdentifier("backup.counts")
    }

    private func line(_ text: String) -> some View {
        Text(text)
            .font(.system(.subheadline))
            .monospacedDigit()
            .foregroundStyle(Ink.secondary)
            .fixedSize(horizontal: false, vertical: true)
    }

    @ViewBuilder
    private var action: some View {
        Group {
            switch backup.step {
            case .ready:
                VStack(spacing: 10) {
                    if let problem = backup.problem {
                        Text(problem.message)
                            .font(.system(.footnote, weight: .medium))
                            .foregroundStyle(Accent.alarm)
                            .fixedSize(horizontal: false, vertical: true)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    PrimaryGlassButton(title: backup.receiver.map {
                        backup.isYours ? String(localized: "Import into my profile") : String(localized: "Import into \($0)")
                    } ?? String(localized: "Import")) {
                        backup.confirm()
                    }
                    .accessibilityIdentifier("backup.confirm")
                }
            case .waiting:
                ProgressView("Waiting for iCloud…").frame(minHeight: Metrics.buttonHeight)
            case .writing:
                ProgressView().frame(minHeight: Metrics.buttonHeight)
            case .reading, .done, .refused:
                EmptyView()
            }
        }
        .padding(.horizontal, Metrics.hPadding)
        .padding(.bottom, 4)
        .frame(maxWidth: Metrics.maxContentWidth)
        .frame(maxWidth: .infinity)
    }
}
