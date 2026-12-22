// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftUI

/// Everybody else's routines, as they were when "Copy from a profile" was tapped.
struct CopyRoutinesRequest: Identifiable {
    struct Routine: Identifiable {
        /// Its place in the list. Two people can hold the same routine under one id, once a
        /// backup has been imported twice.
        let id: Int
        let draft: RoutineDraft
        let summary: RoutineSummary
    }

    struct Owner: Identifiable {
        let person: Profiles.Person
        let routines: [Routine]
        var id: Profile.ID { person.id }
    }

    let id = UUID()
    let owners: [Owner]

    init(_ sources: [Profiles.RoutineSource]) {
        var next = 0
        owners = sources.map { source in
            Owner(person: source.person, routines: source.routines.map { draft in
                defer { next += 1 }
                return Routine(id: next, draft: draft, summary: RoutineSummary(previewing: draft))
            })
        }
    }

    var routines: [Routine] { owners.flatMap(\.routines) }
}

/// Which routines to copy: a tap ticks one, and Copy adds the ticked ones.
struct CopyRoutinesSheet: View {
    let request: CopyRoutinesRequest
    /// The first routine copied, for Today to turn to.
    let onCopied: (UUID) -> Void

    @Environment(TemplateStore.self) private var templates
    @Environment(\.dismiss) private var dismiss

    @State private var picked: Set<Int>
    @State private var saveFailed = false
    /// The sheet is still there while it slides away, and a second tap would copy them again.
    @State private var copied = false

    init(request: CopyRoutinesRequest, onCopied: @escaping (UUID) -> Void) {
        self.request = request
        self.onCopied = onCopied
        // With only one there is nothing to choose.
        _picked = State(initialValue: request.routines.count == 1 ? [0] : [])
    }

    var body: some View {
        NavigationStack {
            List {
                ForEach(request.owners) { owner in
                    Section(owner.person.name) {
                        ForEach(owner.routines) { row($0) }
                    }
                }
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .background { AppBackground() }
            .overlay {
                if request.owners.isEmpty {
                    Text("No routines to copy yet.")
                        .font(.system(.body))
                        .foregroundStyle(Ink.secondary)
                        .multilineTextAlignment(.center)
                        .padding(Metrics.hPadding)
                }
            }
            .safeAreaBar(edge: .bottom) { if !request.owners.isEmpty { footer } }
            .navigationTitle("Copy routines")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                        .tint(Accent.graphite)
                }
            }
        }
        .presentationDetents([.medium, .large])
        .sensoryFeedback(.selection, trigger: picked)
    }

    private func row(_ routine: CopyRoutinesRequest.Routine) -> some View {
        let isPicked = picked.contains(routine.id)
        return Button {
            picked.formSymmetricDifference([routine.id])
        } label: {
            HStack(spacing: 12) {
                Image(systemName: isPicked ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(isPicked ? Accent.bleu : Ink.tertiary)
                    .font(.system(.title3))
                VStack(alignment: .leading, spacing: 2) {
                    Text(routine.summary.name)
                        .font(.system(.body, weight: .medium))
                        .foregroundStyle(Ink.primary)
                    Text(routine.summary.metaLine)
                        .font(.system(.footnote))
                        .monospacedDigit()
                        .foregroundStyle(Ink.secondary)
                }
                .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isPicked ? [.isSelected] : [])
        .accessibilityIdentifier("copyRoutines.row.\(routine.id)")
    }

    private var footer: some View {
        VStack(spacing: 10) {
            if saveFailed {
                Text("Couldn't save. Try again.")
                    .font(.footnote)
                    .foregroundStyle(Accent.alarm)
            }
            PrimaryGlassButton(title: String(localized: "Copy"), systemImage: "square.on.square", action: copy)
                .disabled(picked.isEmpty)
                .accessibilityIdentifier("copyRoutines.copy")
        }
        .padding(.horizontal, Metrics.hPadding)
        .padding(.top, 10)
        .padding(.bottom, 6)
        .frame(maxWidth: Metrics.maxContentWidth)
        .frame(maxWidth: .infinity)
    }

    private func copy() {
        guard !copied else { return }
        if let first = templates.addCopies(of: request.routines.filter { picked.contains($0.id) }.map(\.draft)) {
            copied = true
            onCopied(first)
            dismiss()
        } else {
            // Said here, so the app-wide alert does not say it a second time.
            saveFailed = true
            templates.saveError = nil
        }
    }
}
