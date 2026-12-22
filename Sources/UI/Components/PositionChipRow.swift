// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import SwiftUI

/// How the hand is set, then the exercises this person has named. "Other exercise…", the last
/// chip, names one.
///
/// Every place that builds a grip uses this row, and hides its edge and finger controls while
/// the grip is an exercise. It writes the whole grip rather than its position, because an
/// exercise keeps no edge and no fingers for the way back: see `choose`.
struct PositionChipRow: View {
    /// The caps line above the chips: GRIP, or POSITION where a GRIP heading is already there.
    let heading: String
    @Binding var grip: GripSpec
    /// Positions the routine being edited already uses. Unsaved, so no record has them yet.
    var alsoUsed: [GripPosition] = []
    /// What the name alert is drawn in, for a row sitting on a surface darker than the window:
    /// the alert belongs to the window, and took white text onto its own light glass.
    var alertScheme: ColorScheme?
    /// Told while the name alert is up.
    var onNaming: (Bool) -> Void = { _ in }

    @Environment(\.modelContext) private var context
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// Read once as the row appears: nothing here moves under a finger, and a name typed here
    /// stays on offer after another chip is tried.
    @State private var exercises: [GripPosition] = []
    /// The last finger grip, whose edge and fingers come back when an exercise is left.
    @State private var hand = GripSpec()
    @State private var isNaming = false
    @State private var typed = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            CapsLabel(heading)
            ChipGrid(base: 3, lastFillsRow: true) { chips }
            if grip.position == .fingerCurl {
                Text("Start in half crimp and curl your fingers into the edge.")
                    .font(.system(.caption))
                    .foregroundStyle(Ink.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .sensoryFeedback(.selection, trigger: grip.position)
        // Not in `choose`: a new max's own rail of grips can pick an exercise too.
        .onChange(of: grip) { old, new in
            if new.position.isExercise, !old.position.isExercise { hand = old }
        }
        .onAppear { exercises = UsedExercises.positions(in: context, alsoUsed: alsoUsed) }
        .background { alertHost }
        .onChange(of: isNaming) { onNaming(isNaming) }
    }

    private var alertHost: some View {
        Color.clear
            .alert("Exercise name", isPresented: $isNaming) {
                TextField("Exercise name", text: $typed)
                    .textInputAutocapitalization(.sentences)
                Button("Cancel", role: .cancel) {}
                Button("Save", action: name)
                    .disabled(GripPosition.exercise(named: typed) == nil)
            }
            .environment(\.colorScheme, alertScheme ?? colorScheme)
    }

    @ViewBuilder
    private var chips: some View {
        ForEach(options, id: \.rawValue) { position in
            Chip(title: position.name, isSelected: position == grip.position) { choose(position) }
        }
        Chip(title: String(localized: "Other exercise…"), isSelected: false) {
            typed = ""
            isNaming = true
        }
        .accessibilityIdentifier("grip.other")
    }

    /// A position written by a newer build is in neither list and still gets a chip — the
    /// reason `GripPosition` is an open struct. Dropping it would let this build silently
    /// rewrite the set.
    private var options: [GripPosition] {
        let offered = GripPosition.known + exercises
        return offered.contains(grip.position) ? offered : offered + [grip.position]
    }

    private func name() {
        guard let exercise = GripPosition.exercise(named: typed) else { return }
        if !exercises.contains(exercise) { exercises.append(exercise) }
        choose(exercise)
    }

    private func choose(_ position: GripPosition) {
        let hand = grip.position.isExercise ? hand : grip
        // The edge and finger controls come and go only between an exercise and a grip.
        let changesKind = position.isExercise != grip.position.isExercise
        withAnimation(changesKind ? Motion.state(reduceMotion) : nil) {
            grip = GripSpec(edgeMM: hand.edgeMM, fingers: hand.fingers, position: position)
        }
    }
}

/// The exercises one person has named, newest first: derived from the records that use them,
/// never a list of its own, so there is nothing to keep, sync or clean up.
enum UsedExercises {
    /// A row of chips, not a library.
    static let limit = 12

    @MainActor
    static func positions(in context: ModelContext, alsoUsed: [GripPosition] = []) -> [GripPosition] {
        var lastUsed: [GripPosition: Date] = [:]
        func note(_ position: GripPosition, _ date: Date) {
            guard position.hasCleanName else { return }
            lastUsed[position] = max(date, lastUsed[position] ?? .distantPast)
        }
        for position in alsoUsed { note(position, .distantFuture) }
        for routine in (try? context.fetch(FetchDescriptor<SessionTemplate>())) ?? [] {
            for set in routine.sets { note(set.grip.position, routine.updatedAt) }
        }
        // Only the rows that name one: maxes and tests are never pruned.
        let maxes = FetchDescriptor<MaxRecord>(predicate: #Predicate { $0.positionRaw.starts(with: "~") })
        for record in (try? context.fetch(maxes)) ?? [] {
            note(GripPosition(record.positionRaw), record.recordedAt)
        }
        var tests = FetchDescriptor<CriticalForceRecord>(predicate: #Predicate { $0.positionRaw.starts(with: "~") })
        tests.propertiesToFetch = [\.positionRaw, \.recordedAt]
        for record in (try? context.fetch(tests)) ?? [] {
            note(GripPosition(record.positionRaw), record.recordedAt)
        }
        return lastUsed
            .sorted { $0.value != $1.value ? $0.value > $1.value : $0.key.rawValue < $1.key.rawValue }
            .prefix(limit)
            .map(\.key)
    }
}
