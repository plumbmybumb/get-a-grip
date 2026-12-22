// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.
#if DEBUG
import SwiftUI
import SwiftData

/// In-memory, interactive QA entry point. No sample logs or maxes reach the real store.
struct DebugSummaryPreview: View {
    @State private var preview = SummaryPreviewState()
    var onDone: () -> Void

    @State private var showLog = ProcessInfo.processInfo.arguments.contains("-previewLog")

    var body: some View {
        SessionSummaryView(template: preview.template, plan: preview.plan, reps: preview.reps,
            startedAt: preview.finishedAt.addingTimeInterval(-180), finishedAt: preview.finishedAt,
            didAnyWork: true, onDone: onDone)
            .sheet(isPresented: $showLog) {
                SessionLogSheet { showLog = false }
            }
            .environment(preview.store)
            .modelContainer(preview.container)
            // Match the production root when auditing the largest supported text.
            .dynamicTypeSize(...DynamicTypeSize.accessibility3)
            .background { AppBackground() }
    }
}

/// Retain the context and its container together across SwiftUI view updates.
@MainActor
private final class SummaryPreviewState {
    let container: ModelContainer
    let template: SessionTemplate
    let plan: SessionPlan
    let reps: [RepSummary]
    let store: TemplateStore
    let finishedAt = Date()

    init() {
        let container = try! ModelContainer(for: SessionTemplate.self, WorkoutLog.self, MaxRecord.self, CriticalForceRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        self.container = container
        let arguments = ProcessInfo.processInfo.arguments
        if arguments.contains("-previewStopped") {
            template = SessionTemplate(draft: .starter, sortIndex: 0)
            plan = RoutineDraft.starter.plan
            reps = Self.stoppedEarly(plan, measured: !arguments.contains("-previewNoGauge"))
            store = Self.store(over: container)
            return
        }
        let previewHands = arguments.contains("-previewHandMaxes")
        let defaultGrips = [
            GripSpec(edgeMM: 20, fingers: .four, position: .halfCrimp),
            GripSpec(edgeMM: 20, fingers: .frontThree, position: .halfCrimp),
            GripSpec(edgeMM: 20, fingers: .middleTwo, position: .openHand),
            GripSpec(edgeMM: 15, fingers: .four, position: .fullCrimp),
            GripSpec(edgeMM: 20, fingers: .four, position: .drag),
            GripSpec(edgeMM: 45, fingers: .four, position: .pinch)
        ]
        let grips = previewHands ? Array(repeating: defaultGrips[0], count: 3) : defaultGrips
        var draft = RoutineDraft.blank(named: "Daily routine · preview")
        draft.plan.sets = grips.map { SetPlan(grip: $0, repsPerSide: 1) }
        draft.plan.handMode = .bothHands
        plan = draft.plan
        template = SessionTemplate(draft: draft, sortIndex: 0)
        reps = grips.enumerated().map { index, grip in
            var rep = RepSummary()
            rep.setIndex = index
            rep.grip = grip
            rep.side = previewHands ? [Side.left, .right, .both][index] : .both
            rep.heldSeconds = 10
            rep.peakKg = previewHands ? [35.0, 30.0, 45.0][index] : Double(12 + index)
            rep.avgKg = Double(10 + index)
            rep.outcome = .completed
            return rep
        }
        if previewHands {
            container.mainContext.insert(MaxRecord(grip: grips[0], kg: 40, source: .manual, side: .both))
            try! container.mainContext.save()
        }
        store = Self.store(over: container)
    }

    private static func store(over container: ModelContainer) -> TemplateStore {
        TemplateStore(context: container.mainContext,
            clock: DayClock(), settings: SettingsStore(), personal: PersonalSettings(),
            storageMode: .localOnly, reminders: nil,
            unsavedSessions: UnsavedSessionDraftStore(directory: .temporaryDirectory))
    }

    /// The starter routine ended on its tenth pull: both hands, nine finished of 36.
    private static func stoppedEarly(_ plan: SessionPlan, measured: Bool) -> [RepSummary] {
        PlanMath.sequence(for: plan).prefix(10).enumerated().map { index, slot in
            var rep = RepSummary()
            rep.setIndex = slot.setIndex
            rep.repIndex = slot.repIndex
            rep.side = slot.side
            rep.grip = slot.grip
            rep.targetSeconds = slot.holdSeconds
            rep.outcome = index == 9 ? .aborted : .completed
            rep.heldSeconds = index == 9 ? 4 : Double(slot.holdSeconds)
            if measured {
                rep.peakKg = (slot.side == .left ? 24 : 21.5) + Double(index % 3)
                rep.avgKg = rep.peakKg - 2
            }
            return rep
        }
    }
}
#endif
