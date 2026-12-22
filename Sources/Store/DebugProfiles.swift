// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

#if DEBUG
import Foundation
import SwiftData
import UserNotifications

/// Other people, for headless runs. `-profilesFolder <name>` keeps a run's people in a
/// folder of its own, so a test never lists, opens or deletes those of whoever else has
/// used the simulator; without it every other argument here is ignored.
@MainActor
enum DebugProfiles {
    static func folders() -> ProfileFolders {
        guard let name = value(after: "-profilesFolder") else { return .standard }
        let folders = ProfileFolders(root: .applicationSupportDirectory
            .appending(path: "Profiles-\(name)", directoryHint: .isDirectory))
        if has("-resetProfiles") { try? FileManager.default.removeItem(at: folders.root) }
        // `-seedProfile <name>`: one more person, with a routine, three sessions and a max
        // that look like nobody else's.
        if let person = value(after: "-seedProfile"),
           !folders.everybody().contains(where: { $0.card.name == person }),
           let id = try? folders.add(name: person) {
            seed(person, in: folders.folder(of: id))
            // `-showProfile`: the run opens on them.
            if has("-showProfile") { try? folders.write(ProfileFolders.Notes(lastShown: id)) }
        }
        // `-damageProfiles`: every database there is turned into something that is not one.
        if has("-damageProfiles") {
            for (id, _) in folders.everybody() {
                let store = folders.folder(of: id).appending(path: "Doigt.store")
                for suffix in ["-wal", "-shm"] {
                    try? FileManager.default.removeItem(at: URL(filePath: store.path + suffix))
                }
                try? Data("not a database".utf8).write(to: store)
            }
        }
        return folders
    }

    /// `-saveOnSwitch`: a change of person always lands in the middle of saves. Twenty go to
    /// the outgoing database from another thread, and one change is left unsaved on the main
    /// context, where the screens' own rows live.
    static func saveOnSwitch(_ profiles: Profiles) {
        guard has("-saveOnSwitch") else { return }
        profiles.willChange = { outgoing in
            let container = outgoing.container
            Task.detached {
                for round in 0..<20 {
                    let context = ModelContext(container)
                    guard let log = newestLog(in: context) else { return }
                    log.notes = "saved \(round)"
                    try? context.save()
                }
            }
            newestLog(in: container.mainContext)?.fingerStrainRaw = FingerStrain.worked.rawValue
        }
    }

    /// `-leaveUnsaved`: whoever the run opens on has a finished session nobody saved.
    static func leaveUnsaved(_ profiles: Profiles) {
        guard has("-leaveUnsaved") else { return }
        let grip = GripSpec(edgeMM: 20, fingers: .four, position: .halfCrimp)
        let plan = SessionPlan(name: "Left behind", sets: [SetPlan(grip: grip, repsPerSide: 1)]).executable
        let reps = PlanMath.sequence(for: plan).map {
            RepSummary(setIndex: $0.setIndex, repIndex: $0.repIndex, side: $0.side, grip: $0.grip,
                       targetSeconds: $0.holdSeconds, heldSeconds: Double($0.holdSeconds),
                       peakKg: 12, avgKg: 11, outcome: .completed)
        }
        try? profiles.active.templates.unsavedSessions.write(UnsavedSessionDraft(
            id: UUID(uuid: (0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)), plan: plan, reps: reps,
            startedAt: .now.addingTimeInterval(-60), finishedAt: .now, templateID: nil, templateName: plan.name))
    }

    private nonisolated static func newestLog(in context: ModelContext) -> WorkoutLog? {
        var newest = FetchDescriptor<WorkoutLog>(sortBy: [SortDescriptor(\.startedAt, order: .reverse)])
        newest.fetchLimit = 1
        return try? context.fetch(newest).first
    }

    private static func seed(_ person: String, in folder: URL) {
        guard let container = try? ProfileStorage.openExtra(in: folder) else { return }
        // Not `mainContext`: this container is gone again before the app opens its own.
        let context = ModelContext(container)
        let grip = GripSpec(edgeMM: 15, fingers: .four, position: .openHand)
        var draft = RoutineDraft.starter
        draft.remindersEnabled = false
        draft.plan = SessionPlan(name: "\(person)'s routine", sets: [SetPlan(grip: grip, repsPerSide: 2)])
        let routine = SessionTemplate(draft: draft.normalized, sortIndex: 0)
        context.insert(routine)
        let plan = draft.normalized.plan.executable
        for daysAgo in 1...3 {
            let day = DayStamp.today() - daysAgo
            let started = day.date().addingTimeInterval(18 * 3600)
            let reps = PlanMath.sequence(for: plan).map {
                RepSummary(setIndex: $0.setIndex, repIndex: $0.repIndex, side: $0.side, grip: $0.grip,
                           targetSeconds: $0.holdSeconds, heldSeconds: Double($0.holdSeconds),
                           peakKg: 12, avgKg: 11, outcome: .completed)
            }
            context.insert(WorkoutLog(plan: plan, templateID: routine.id, templateName: routine.name,
                                      sessionsPerDayTarget: 1, reps: reps, startedAt: started,
                                      finishedAt: started.addingTimeInterval(Double(PlanMath.totalSeconds(plan))),
                                      day: day))
        }
        context.insert(MaxRecord(grip: grip, kg: 18, source: .measured, side: .both,
                                 recordedAt: (DayStamp.today() - 4).date().addingTimeInterval(10 * 3600)))
        try? context.save()
    }

    /// `-remindIn <seconds>`: one real notification, under the id a routine's reminder has.
    static func remindIfRequested() async {
        guard let seconds = value(after: "-remindIn").flatMap(Double.init) else { return }
        let center = UNUserNotificationCenter.current()
        guard (try? await center.requestAuthorization(options: [.alert, .sound])) == true else { return }
        // The launch's own plan replaces every reminder there is, this one included.
        try? await Task.sleep(for: .seconds(4))
        let content = UNMutableNotificationContent()
        content.title = "Reminder under test"
        try? await center.add(UNNotificationRequest(
            identifier: ReminderPlanner.identifier(routine: UUID(), slot: ReminderTime(hour: 7, minute: 30)),
            content: content,
            trigger: UNTimeIntervalNotificationTrigger(timeInterval: seconds, repeats: false)))
    }

    private static func has(_ argument: String) -> Bool {
        ProcessInfo.processInfo.arguments.contains(argument)
    }

    private static func value(after argument: String) -> String? {
        let arguments = ProcessInfo.processInfo.arguments
        guard let at = arguments.firstIndex(of: argument), at + 1 < arguments.count else { return nil }
        return arguments[at + 1]
    }
}
#endif
