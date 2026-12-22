// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import SwiftUI
import XCTest
@testable import Doigt

/// Choosing "Rest after both hands" in the builder: one tap that changes one thing.
@MainActor
final class RestAfterBothHandsBuilderTests: XCTestCase {
    /// The Rhythm page's own menu, writing into `draft` the way the builder does.
    private func choose(_ title: String, in draft: inout RoutineDraft) throws {
        var edited = draft
        let page = RhythmSection(access: DraftAccess { change in change(&edited) },
                                 defaults: draft.plan.routineLevel, firstSetReps: 3)
        try XCTUnwrap(page.restMenu).choose(title)
        draft = edited
    }

    private func menu(_ mode: HandMode) -> TitleMenu? {
        var plan = SessionPlan()
        plan.handMode = mode
        return RhythmSection(access: DraftAccess { _ in }, defaults: plan, firstSetReps: 3).restMenu
    }

    func testTheChoiceIsOfferedOnlyWhileTheHandsAlternate() {
        for mode in [HandMode.alternateEachRep, .alternateRounds] {
            XCTAssertEqual(menu(mode)?.choices, ["Rest between pulls", "Rest after both hands"])
            XCTAssertEqual(menu(mode)?.otherChoices(than: mode.restTitle).count, 1)
        }
        XCTAssertNil(menu(.alternateEachSet))
        XCTAssertNil(menu(.bothHands))
    }

    /// Everything an existing routine holds, before and after: only the hands may differ.
    func testSwitchingAnExistingRoutineChangesNothingElse() throws {
        let container = try ModelContainer(for: TestFixtures.schema, configurations: [
            ModelConfiguration(schema: TestFixtures.schema, isStoredInMemoryOnly: true, cloudKitDatabase: .none)])
        let reminders = ReminderRecorder()
        let store = TemplateStore(context: container.mainContext, clock: DayClock(), settings: SettingsStore(),
                                  personal: PersonalSettings(), storageMode: .localOnly,
                                  reminders: reminders.planner,
                                  unsavedSessions: UnsavedSessionDraftStore(
                                    directory: .temporaryDirectory.appending(path: "rounds-\(UUID().uuidString)")))
        var draft = RoutineDraft.blank(named: "Morning")
        draft.plan.handMode = .alternateEachRep
        draft.plan.startingHand = .right
        draft.plan.holdSeconds = 7
        draft.plan.restSeconds = 25
        draft.plan.setBreakSeconds = 90
        draft.plan.leadInSeconds = 6
        draft.plan.thresholdKg = 3
        draft.plan.waitForReleaseBeforeRest = false
        draft.plan.sets = [
            SetPlan(grip: GripSpec(), repsPerSide: 6, targetLoKg: 8, targetHiKg: 12),
            SetPlan(grip: GripSpec(edgeMM: 15, fingers: .frontTwo, position: .openHand), repsPerSide: 4,
                    holdSeconds: 5, restSeconds: 45, targetLoPercent: 0.3, targetHiPercent: 0.4),
        ]
        draft.sessionsPerDay = 2
        draft.reminders = [ReminderTime(hour: 7, minute: 15), ReminderTime(hour: 21, minute: 40)]
        draft.remindersEnabled = true
        let first = try XCTUnwrap(store.create(.blank(named: "Another")))
        let routine = try XCTUnwrap(store.create(draft))
        let now = Date()
        let log = try XCTUnwrap(store.recordSession(
            plan: routine.plan, template: routine, reps: [], startedAt: now.addingTimeInterval(-600),
            finishedAt: now, rpe: nil))

        let before = routine.draft
        let order = (first.sortIndex, routine.sortIndex)
        let history = (log.planData, log.resultsData, log.templateID, log.templateName)

        var edited = before
        try choose("Rest after both hands", in: &edited)
        XCTAssertTrue(store.update(routine, with: edited))

        var expected = before
        expected.plan.handMode = .alternateRounds
        XCTAssertEqual(routine.draft, expected, "The hands, and nothing else")
        XCTAssertEqual(routine.draft.plan.sets.map(\.id), before.plan.sets.map(\.id))
        XCTAssertEqual(first.sortIndex, order.0)
        XCTAssertEqual(routine.sortIndex, order.1)
        XCTAssertEqual(log.planData, history.0)
        XCTAssertEqual(log.resultsData, history.1)
        XCTAssertEqual(log.templateID, history.2)
        XCTAssertEqual(log.templateName, history.3)

        // And back: exactly the routine it was.
        var back = routine.draft
        try choose("Rest between pulls", in: &back)
        XCTAssertTrue(store.update(routine, with: back))
        XCTAssertEqual(routine.draft, before)
    }

    func testAnotherHandsModeTurnsItOffAndComingBackStartsPlain() {
        var mode = HandMode.alternateRounds
        let picker = Binding(get: { mode }, set: { mode = $0 }).pickerChoice
        XCTAssertEqual(picker.wrappedValue, .alternateEachRep, "Alternate stays the selected segment")
        picker.wrappedValue = .alternateEachRep
        XCTAssertEqual(mode, .alternateRounds, "Tapping it again changes nothing")
        picker.wrappedValue = .bothHands
        picker.wrappedValue = .alternateEachRep
        XCTAssertEqual(mode, .alternateEachRep)
    }

    /// The row compares on its title. Without that, choosing the other rest left the old
    /// title on screen until something else re-ran the row.
    func testTheRestRowIsRedrawnWhenOnlyItsTitleOrItsMenuChanges() {
        func row(_ mode: HandMode) -> TimingStepper {
            TimingStepper(kind: .rest(title: mode.restTitle), value: 20, onChange: { _ in }, titleMenu: menu(mode))
        }
        XCTAssertEqual(row(.alternateRounds), row(.alternateRounds))
        XCTAssertNotEqual(row(.alternateRounds), row(.alternateEachRep))
        XCTAssertNotEqual(row(.alternateEachRep), row(.bothHands), "The title is the same; the menu goes")
    }

    func testTheHandMarksPairUpOnlyThere() {
        XCTAssertEqual(HandOrderStrip.groupSize(.alternateRounds), 2)
        for mode in [HandMode.alternateEachRep, .alternateEachSet, .bothHands] {
            XCTAssertEqual(HandOrderStrip.groupSize(mode), 1)
        }
    }
}
