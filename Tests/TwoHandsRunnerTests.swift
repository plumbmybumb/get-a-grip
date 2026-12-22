// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest
@testable import Doigt

/// What the screens are told in a routine that rests after both hands: the two grips and the
/// short switch in the snapshot, the two fills outside it, and which layout draws them.
@MainActor
final class TwoHandsRunnerTests: XCTestCase {
    @MainActor
    private struct Ride {
        let session: RunnerSession
        let activity: RunnerActivityRecorder
        var micros: UInt32 = 0

        mutating func pull(_ kg: Double = 10, seconds: Double) {
            for _ in 0..<Int((seconds * 20).rounded()) {
                session.send(.sample(ForceSample(kg: kg, deviceMicros: micros)))
                micros &+= 50_000
            }
        }

        mutating func letGo() { pull(0, seconds: 0.1) }

        func wait(_ seconds: Double) {
            for _ in 0..<Int((seconds * 4).rounded()) { session.debugAdvanceClock(by: 0.25) }
        }
    }

    /// 2 s holds, 20 s after both hands, a 60 s break that holds a 10 s lead-in.
    private func ride(_ mode: HandMode = .alternateRounds, perSide: Int = 2, rest: Int = 20, leadIn: Int = 10,
                      timerOnly: Bool = false, starts: Bool = true) -> Ride {
        var draft = RoutineDraft.blank(named: "Two hands")
        draft.plan.handMode = mode
        draft.plan.holdSeconds = 2
        draft.plan.restSeconds = rest
        draft.plan.setBreakSeconds = 60
        draft.plan.leadInSeconds = leadIn
        draft.plan.waitForReleaseBeforeRest = true
        draft.plan.sets = [SetPlan(grip: GripSpec(), repsPerSide: perSide),
                           SetPlan(grip: GripSpec(edgeMM: 15, fingers: .frontTwo), repsPerSide: perSide)]
        let client = RecordingProgressorClient()
        let device = DeviceStore(client: client)
        client.setState(.connected)
        let activity = RunnerActivityRecorder()
        let session = RunnerSession(template: SessionTemplate(draft: draft, sortIndex: 0), device: device,
                                    timerOnly: timerOnly, liveActivity: activity, cues: RunnerCueRecorder(),
                                    draftStore: nil, activityStartDelay: nil)
        if starts { session.send(.start) }
        return Ride(session: session, activity: activity)
    }

    // MARK: - The snapshot

    func testOnlyRestAfterBothHandsTurnsTheTwoHandsOn() {
        for mode in HandMode.allCases {
            let ride = ride(mode)
            XCTAssertEqual(ride.session.snapshot.showsTwoHands, mode == .alternateRounds, "\(mode)")
            if mode != .alternateRounds {
                XCTAssertNil(ride.session.snapshot.leftGrip)
                XCTAssertNil(ride.session.snapshot.rightGrip)
            }
        }
    }

    /// The table of moments, in the order a session meets them.
    func testEveryMomentPicksItsLayoutItsHandAndItsWarning() {
        var ride = ride()
        let session = ride.session
        func expect(_ phase: RunnerPhase, rest: Bool, hand: Side?, line: UInt = #line) {
            XCTAssertEqual(session.snapshot.phase, phase, line: line)
            XCTAssertEqual(session.snapshot.showsRestFocus, rest, line: line)
            XCTAssertEqual(session.snapshot.highlightedHand, hand, line: line)
        }
        XCTAssertTrue(RunnerSnapshot(phase: .idle, leftGrip: GripSpec(), rightGrip: GripSpec()).showsRestFocus,
                      "Connecting opens on the rest card")
        expect(.leadIn(slot: 0), rest: true, hand: nil)
        ride.wait(10)
        expect(.armed(slot: 0), rest: false, hand: .left)
        ride.pull(seconds: 1)
        expect(.working(slot: 0), rest: false, hand: .left)
        ride.pull(seconds: 1.5)
        expect(.releasing(slot: 0), rest: false, hand: .left)
        ride.letGo()
        expect(.resting(slot: 0), rest: true, hand: .right)
        XCTAssertTrue(session.snapshot.isHandSwitch)
        XCTAssertEqual(session.snapshot.scheduledRestSeconds, 5, "Far under the ten-second threshold")
        ride.wait(5)
        expect(.armed(slot: 1), rest: false, hand: .right)
        ride.pull(seconds: 2.5)
        ride.letGo()
        expect(.resting(slot: 1), rest: true, hand: nil)
        XCTAssertFalse(session.snapshot.isHandSwitch)

        session.send(.pause)
        expect(.paused(before: .resting(slot: 1)), rest: true, hand: nil)
        session.send(.resume)
        ride.wait(20)
        ride.pull(seconds: 1)
        session.send(.pause)
        expect(.paused(before: .working(slot: 2)), rest: false, hand: .left)
    }

    func testTheShortSwitchKeepsItsCardWhilePaused() {
        var ride = ride(leadIn: 0)
        ride.pull(seconds: 2.5)
        ride.letGo()
        XCTAssertEqual(ride.session.snapshot.screenBorderCue(timerOnly: false, measuredSignalIsLive: true), .switching)
        ride.session.send(.pause)
        XCTAssertTrue(ride.session.snapshot.showsRestFocus)
        XCTAssertTrue(ride.session.snapshot.isHandSwitch)
    }

    /// The phase has moved on to the pull that was skipped; the hand has not let go.
    func testAfterASkipAtLetGoTheHandOnTheEdgeStaysTheOneInColour() {
        var ride = ride(leadIn: 0)
        ride.pull(seconds: 2.5)
        XCTAssertEqual(ride.session.snapshot.phase, .releasing(slot: 0))
        ride.session.send(.skipRep)
        XCTAssertEqual(ride.session.snapshot.phase, .releasing(slot: 1))
        XCTAssertEqual(ride.session.snapshot.highlightedHand, .left)
    }

    func testInASetBreakBothHandsShowTheNextSetsGrip() {
        var ride = ride(perSide: 1, leadIn: 0)
        for _ in 0..<2 {
            ride.pull(seconds: 2.5)
            ride.letGo()
            if case .resting(slot: 0) = ride.session.snapshot.phase { ride.wait(5) }
        }
        XCTAssertTrue(ride.session.snapshot.isSetBreak)
        XCTAssertEqual(ride.session.snapshot.leftGrip?.fingers, .frontTwo)
        XCTAssertEqual(ride.session.snapshot.rightGrip?.fingers, .frontTwo)
    }

    // MARK: - The fills stay out of the snapshot

    func testAFillMovesWithoutTouchingTheSnapshot() {
        var ride = ride(leadIn: 0)
        ride.pull(seconds: 2.5)
        ride.letGo()
        ride.wait(5)
        ride.pull(seconds: 2.5)
        ride.letGo()
        ride.wait(4)
        let before = ride.session.snapshot
        let left = ride.session.leftRecovery
        let right = ride.session.rightRecovery
        ride.session.debugAdvanceClock(by: 0.05)
        XCTAssertEqual(ride.session.snapshot, before)
        XCTAssertGreaterThan(ride.session.leftRecovery, left)
        XCTAssertGreaterThan(ride.session.rightRecovery, right)
        XCTAssertGreaterThan(ride.session.leftRecovery, ride.session.rightRecovery, "The left hand let go first")
    }

    func testOtherModesNeverMoveTheFills() {
        var ride = ride(.alternateEachRep, leadIn: 0)
        ride.pull(seconds: 2.5)
        ride.letGo()
        ride.wait(3)
        XCTAssertEqual(ride.session.leftRecovery, 1)
        XCTAssertEqual(ride.session.rightRecovery, 1)
    }

    // MARK: - One countdown from a set break into its lead-in

    /// Every hands mode: the bar's layer and its length are the break's until the pull is due.
    func testASetBreakAndItsLeadInAreOneBar() {
        for mode in HandMode.allCases {
            let ride = ride(mode, perSide: 1, timerOnly: true)
            let session = ride.session
            while !session.snapshot.isSetBreak, !session.isFinished { ride.wait(0.25) }
            let bar = session.snapshot.countdownID
            XCTAssertEqual(session.snapshot.scheduledRestSeconds, 60, "\(mode)")
            var last = session.phaseRemainingFraction ?? 0
            while session.snapshot.phase.isCountingDown {
                XCTAssertEqual(session.snapshot.countdownID, bar, "\(mode)")
                XCTAssertLessThanOrEqual(session.phaseRemainingFraction ?? 0, last, "\(mode): it never refills")
                last = session.phaseRemainingFraction ?? 0
                ride.wait(0.25)
            }
            XCTAssertLessThan(last, 0.02, "\(mode)")
        }
    }

    func testALeadInOfItsOwnStartsFull() {
        let ride = ride(timerOnly: true)
        XCTAssertEqual(ride.session.snapshot.countdownID, ~0)
        XCTAssertEqual(ride.session.phaseRemainingFraction ?? 0, 1, accuracy: 0.02)
        ride.wait(12.5)
        ride.session.send(.skipSet)
        XCTAssertEqual(ride.session.snapshot.phase, .leadIn(slot: 4))
        XCTAssertFalse(ride.session.snapshot.isBreakLeadIn)
        XCTAssertEqual(ride.session.snapshot.countdownID, ~4)
        XCTAssertEqual(ride.session.phaseRemainingFraction ?? 0, 1, accuracy: 0.02)
    }

    // MARK: - The Live Activity

    func testTheShortSwitchIsItsOwnPhaseOnTheLockScreen() async throws {
        var ride = ride(leadIn: 0, starts: false)
        ride.session.begin()
        defer { ride.session.end() }
        ride.pull(seconds: 2.5)
        ride.letGo()
        await ride.session.lastActivityPush?.value
        let gap = try XCTUnwrap(ride.activity.states.last)
        XCTAssertEqual(gap.phase, .switching)
        XCTAssertEqual(gap.side, .right)
        XCTAssertEqual(gap.repPosition, 1)
        XCTAssertEqual(gap.repTotal, 2)
        XCTAssertNotNil(gap.endsAt)
        XCTAssertTrue(gap.phase.runsCountdown)
        XCTAssertTrue(gap.phase.isActive)

        ride.wait(5)
        ride.pull(seconds: 2.5)
        ride.letGo()
        await ride.session.lastActivityPush?.value
        XCTAssertEqual(ride.activity.states.last?.phase, .resting)
        XCTAssertEqual(ride.activity.states.last?.repPosition, 2)
    }
}

/// The drawing: which rectangle each finger gets, and what stays empty.
final class HandDigitsTests: XCTestCase {
    private func hand(_ fingers: FingerSet, _ side: Side, reservesThumb: Bool = false) -> HandDigits {
        HandDigits(fingers: fingers, side: side, dot: 10, gap: 5, reservesThumb: reservesThumb)
    }

    /// Palm towards you, as under the island: the index fingers meet in the middle.
    func testTheTwoHandsMirrorEachOther() {
        let left = hand(.frontTwo, .left)
        XCTAssertEqual(left.used.map(\.minX).sorted(), [30, 45])
        XCTAssertEqual(left.unused.map(\.minX).sorted(), [0, 15])
        let right = hand(.frontTwo, .right)
        XCTAssertEqual(right.used.map(\.minX).sorted(), [0, 15])
        XCTAssertEqual(right.unused.map(\.minX).sorted(), [30, 45])
        XCTAssertEqual(left.size, right.size)
    }

    func testFingersShareTheHouseProportionsAndOneBaseline() {
        let digits = hand(.four, .right).used
        XCTAssertEqual(digits.map(\.height), HandGeometry.lengthFactor.map { 10 * HandGeometry.barAspect * $0 })
        for digit in digits { XCTAssertEqual(digit.maxY, 10 * HandGeometry.barAspect, accuracy: 0.001) }
        XCTAssertTrue(hand(.four, .right).unused.isEmpty)
    }

    func testAPinchAddsTheThumbUnderTheIndexSide() throws {
        let pinch = FingerSet.four.union(.thumb)
        let right = try XCTUnwrap(hand(pinch, .right).used.last)
        XCTAssertEqual(right.minX, 0)
        XCTAssertGreaterThan(right.width, right.height, "A digit lying down")
        let left = try XCTUnwrap(hand(pinch, .left).used.last)
        XCTAssertEqual(left.maxX, 55)
        XCTAssertGreaterThan(left.minY, 10 * HandGeometry.barAspect)
    }

    /// An exercise has no fingers: one handle in the hand's own box, the same for both hands.
    /// Its bar is the one thing that fills, and nothing beside it moves.
    func testAnExerciseIsOneHandleTheSizeOfTheHand() {
        let box = CGRect(x: 0, y: 0, width: 55, height: 10 * HandGeometry.barAspect)
        for side in [Side.left, .right] {
            let exercise = hand([], side)
            XCTAssertEqual(exercise.handle, box)
            XCTAssertEqual(exercise.used, [HandGeometry.handleBar(in: box)])
            XCTAssertNil(hand(.four, side).handle)
            XCTAssertTrue(exercise.unused.isEmpty)
            XCTAssertEqual(exercise.size, hand(.four, side).size)
            XCTAssertEqual(hand([], side, reservesThumb: true).size, hand(.four, side, reservesThumb: true).size)
        }
    }

    /// A session that pinches in any set keeps the thumb's room in every set.
    func testReservingTheThumbKeepsTheHeight() {
        XCTAssertEqual(hand(.four, .left, reservesThumb: true).size, hand(FingerSet.four.union(.thumb), .left).size)
        XCTAssertLessThan(hand(.four, .left).size.height, hand(.four, .left, reservesThumb: true).size.height)
    }
}
