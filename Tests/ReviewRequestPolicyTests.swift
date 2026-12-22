// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest
@testable import Doigt

final class ReviewRequestPolicyTests: XCTestCase {
    func testAsksFromTheFifthSavedSessionOnwardsAndNeverTwice() {
        XCTAssertEqual(ReviewRequestPolicy.sessionsBeforeAsking, 5)
        XCTAssertFalse(ReviewRequestPolicy.shouldAsk(hangSessionsLogged: 0, alreadyAsked: false))
        XCTAssertFalse(ReviewRequestPolicy.shouldAsk(hangSessionsLogged: 4, alreadyAsked: false))
        XCTAssertTrue(ReviewRequestPolicy.shouldAsk(hangSessionsLogged: 5, alreadyAsked: false))
        // Somebody updating with a long history is asked on their next session, once.
        XCTAssertTrue(ReviewRequestPolicy.shouldAsk(hangSessionsLogged: 40, alreadyAsked: false))
        XCTAssertFalse(ReviewRequestPolicy.shouldAsk(hangSessionsLogged: 5, alreadyAsked: true))
        XCTAssertFalse(ReviewRequestPolicy.shouldAsk(hangSessionsLogged: 400, alreadyAsked: true))
    }

    /// Somebody trying the app on your phone is never asked, however much they train.
    func testNeverAsksAnExtraProfile() {
        XCTAssertFalse(ReviewRequestPolicy.shouldAsk(hangSessionsLogged: 40, alreadyAsked: false, isYou: false))
        XCTAssertTrue(ReviewRequestPolicy.shouldAsk(hangSessionsLogged: 40, alreadyAsked: false, isYou: true))
    }

    /// The store counts for the whole run and Today is rebuilt with every change of person,
    /// so it is the difference since the START that says a session was saved.
    func testADiscardedSessionNeverAsks() {
        XCTAssertFalse(ReviewRequestPolicy.shouldAsk(hangSessionsLogged: 40, alreadyAsked: false, savedSinceStart: 0))
        XCTAssertTrue(ReviewRequestPolicy.shouldAsk(hangSessionsLogged: 40, alreadyAsked: false, savedSinceStart: 1))
    }

    @MainActor
    func testTheOnceFlagPersistsAcrossLaunches() {
        let suite = "ReviewRequestPolicyTests." + UUID().uuidString
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let first = SettingsStore(defaults: defaults)
        XCTAssertFalse(first.reviewRequested, "a fresh install has not asked")
        first.reviewRequested = true
        XCTAssertTrue(SettingsStore(defaults: defaults).reviewRequested, "the once-only flag survives a relaunch")
    }
}
