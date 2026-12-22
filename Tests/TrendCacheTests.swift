// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import SwiftUI
import XCTest
@testable import Doigt

/// The trend History keeps between visits: built once for the same sessions and names, and
/// again as soon as either is different.
@MainActor
final class TrendCacheTests: XCTestCase {
    private let routine = UUID()

    private func session(kg: Double, daysAgo: Int) -> WorkoutLog {
        var rep = RepSummary()
        rep.grip = GripSpec(edgeMM: 20, fingers: .four, position: .halfCrimp)
        rep.avgKg = kg
        rep.peakKg = kg
        rep.heldSeconds = 10
        rep.outcome = .completed
        let day = DayStamp(raw: 20_000 - daysAgo)
        return WorkoutLog(plan: SessionPlan(), templateID: routine, templateName: "Daily",
                          sessionsPerDayTarget: 1, reps: [rep],
                          startedAt: day.date(), finishedAt: day.date(), day: day)
    }

    private func key(_ generation: Int, name: String = "Daily") -> TrendCache.Key {
        TrendCache.Key(generation: generation, routineNames: [routine: name])
    }

    private func loads(_ cache: TrendCache) -> [Double]? {
        cache.model?.routines.first?.series.values.first?.map(\.avgKg)
    }

    func testAFinishedTrendIsNotBuiltAgain() async {
        let cache = TrendCache()
        XCTAssertNil(cache.model)
        await cache.refresh(key(1), logs: [session(kg: 12, daysAgo: 0)])
        XCTAssertEqual(loads(cache), [12])
        // Coming back to the screen asks for the same thing. Other sessions under the same
        // key show that nothing was read.
        await cache.refresh(key(1), logs: [])
        XCTAssertEqual(loads(cache), [12])
    }

    /// A session recorded, deleted and restored, then a routine renamed.
    func testOtherSessionsOrAnotherNameBuildItAgain() async {
        let cache = TrendCache()
        let old = session(kg: 12, daysAgo: 1), new = session(kg: 14, daysAgo: 0)
        await cache.refresh(key(1), logs: [old])
        await cache.refresh(key(2), logs: [new, old])
        XCTAssertEqual(loads(cache), [12, 14])
        await cache.refresh(key(3), logs: [old])
        XCTAssertEqual(loads(cache), [12])
        await cache.refresh(key(4), logs: [new, old])
        XCTAssertEqual(loads(cache), [12, 14])
        await cache.refresh(key(4, name: "Evening"), logs: [new, old])
        XCTAssertEqual(cache.model?.routines.map(\.name), ["Evening"])
    }

    /// The tab left before the build was over: the trend on screen stays, and the next visit
    /// builds the one that was given up.
    func testACancelledBuildIsNotKept() async {
        let cache = TrendCache()
        let old = session(kg: 12, daysAgo: 1), new = session(kg: 14, daysAgo: 0)
        await cache.refresh(key(1), logs: [old])
        let left = Task { await cache.refresh(key(2), logs: [new, old]) }
        left.cancel()
        await left.value
        XCTAssertEqual(loads(cache), [12])
        await cache.refresh(key(2), logs: [new, old])
        XCTAssertEqual(loads(cache), [12, 14])
    }

    /// The deck goes with the last session. What it drew must go too, or the next session
    /// opens on the trend of the deleted ones.
    func testTheTrendOfDeletedSessionsIsNotKeptForTheNextOne() async throws {
        let container = try ModelContainer(for: TestFixtures.schema, configurations: [
            ModelConfiguration(schema: TestFixtures.schema, isStoredInMemoryOnly: true, cloudKitDatabase: .none)])
        let only = session(kg: 12, daysAgo: 0)
        container.mainContext.insert(SessionTemplate(draft: RoutineDraft(templateID: routine), sortIndex: 0))
        container.mainContext.insert(only)
        try container.mainContext.save()
        let settings = resetSettings(SettingsStore()), clock = DayClock(), cache = TrendCache()
        let store = TemplateStore(context: container.mainContext, clock: clock, settings: settings)
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: HistoryView(trend: cache)
            .environment(store).environment(clock).environment(settings).modelContainer(container))
        window.makeKeyAndVisible()
        defer { window.isHidden = true }

        try await waitUntil(timeout: .seconds(20)) { self.loads(cache) == [12] }
        XCTAssertTrue(store.deleteSession(only))
        try await waitUntil(timeout: .seconds(20)) { cache.model == nil }

        // Undo is the same sessions again, under a key that may not have changed.
        await cache.refresh(key(1), logs: [session(kg: 12, daysAgo: 0)])
        XCTAssertEqual(loads(cache), [12])
    }
}
