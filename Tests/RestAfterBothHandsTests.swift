// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest
@testable import Doigt

/// `HandMode.alternateRounds`: one rep is a pull on each hand, the second as soon as the first has let go,
/// and the typed rest only after both. The timing, and how recovered each hand reads.
final class RestAfterBothHandsTests: XCTestCase {

    /// 10 s holds and a 20 s rest, so each hand rests 10 + 20 = 30 s.
    private func rounds(perSide: Int = 3, sets: Int = 1, hold: Int = 10, rest: Int = 20,
                        setBreak: Int = 60, leadIn: Int = 0, first: Side = .left,
                        mode: HandMode = .alternateRounds) -> SessionPlan {
        SessionPlan(sets: (0..<sets).map { SetPlan(grip: grips[$0 % 2], repsPerSide: perSide) },
                    handMode: mode, startingHand: first, holdSeconds: hold, restSeconds: rest,
                    setBreakSeconds: setBreak, leadInSeconds: leadIn)
    }

    /// What the driver takes to load the edge, and then to let go of it. No clock runs, and the
    /// other hand rests.
    private let taking = 0.15625, handover = 0.1875

    private let grips = [GripSpec(edgeMM: 20), GripSpec(edgeMM: 15, fingers: .frontTwo)]

    private func assertFill(_ session: SessionDriver, left: Double, right: Double,
                            _ message: String = "", line: UInt = #line) {
        XCTAssertEqual(session.recovery(.left), left, accuracy: 1e-6, "left \(message)", line: line)
        XCTAssertEqual(session.recovery(.right), right, accuracy: 1e-6, "right \(message)", line: line)
    }

    private func gaps(_ plan: SessionPlan, set: Int = 0, reps: Int, timerOnly: Bool = false) -> [Int] {
        (0..<reps).map { PlanMath.gapAfter(rep: $0, set: set, plan: plan, timerOnly: timerOnly) }
    }

    // MARK: - The gaps

    func testTheRestComesOnlyAfterTheSecondHand() {
        let plan = rounds(sets: 2, leadIn: 5)
        for (timerOnly, between) in [(false, 0), (true, 5)] {
            let rep = [between, 20, between, 20, between]
            XCTAssertEqual(gaps(plan, set: 0, reps: 6, timerOnly: timerOnly), rep + [60])
            XCTAssertEqual(gaps(plan, set: 1, reps: 6, timerOnly: timerOnly), rep + [0])
            // Only what runs takes the lead-in out of the break.
            XCTAssertEqual(PlanMath.sequence(for: plan, timerOnly: timerOnly).map(\.restAfter), rep + [55] + rep + [0])
        }
        XCTAssertEqual(PlanMath.gapAfter(rep: 6, set: 0, plan: plan), 0, "no such pull")
        XCTAssertEqual(PlanMath.gapAfter(rep: 0, set: 2, plan: plan), 0, "no such set")
    }

    func testTheSwitchIsNeverLongerThanTheRest() {
        for (rest, expected) in [(0, [0, 0, 0]), (3, [3, 3, 3]), (5, [5, 5, 5]), (6, [5, 6, 5])] {
            let plan = rounds(perSide: 2, rest: rest)
            XCTAssertEqual(gaps(plan, reps: 3, timerOnly: true), expected)
        }
    }

    func testASetsOwnRestIsTheOneAfterBothHands() {
        var plan = rounds(perSide: 2)
        plan.sets[0].restSeconds = 90
        XCTAssertEqual(gaps(plan, reps: 3), [0, 90, 0])
    }

    func testGapsCountTheSetsThatRun() {
        var plan = rounds(perSide: 1, sets: 3)
        plan.sets[1].repsPerSide = 0
        XCTAssertEqual(PlanMath.gapAfter(rep: 1, set: 0, plan: plan), 60)
        XCTAssertEqual(PlanMath.gapAfter(rep: 1, set: 1, plan: plan), 0, "the emptied set is no set")
    }

    func testTheOtherHandModesKeepTheirTiming() {
        for mode in HandMode.allCases where mode != .alternateRounds {
            let plan = rounds(perSide: 4, sets: 2, leadIn: 5, mode: mode)
            let reps = PlanMath.repCount(plan.sets[0], mode: mode)
            XCTAssertEqual(gaps(plan, reps: reps), Array(repeating: 20, count: reps - 1) + [60], "\(mode)")
            XCTAssertEqual(PlanMath.setSeconds(plan.sets[0], in: plan), 5 + reps * 10 + (reps - 1) * 20, "\(mode)")
        }
    }

    /// 12 pulls of 10 s and five rests of 20 s, and without a gauge six switches of 5 s.
    func testHowLongSixPerSideOfTenOnTwentyOffTakes() {
        let plan = rounds(perSide: 6)
        for (timerOnly, seconds) in [(false, 220), (true, 250)] {
            XCTAssertEqual(PlanMath.setSeconds(plan.sets[0], in: plan, timerOnly: timerOnly), seconds)
            XCTAssertEqual(PlanMath.totalSeconds(plan, timerOnly: timerOnly), seconds)
            XCTAssertEqual(PlanMath.sequence(for: plan, timerOnly: timerOnly).reduce(0) { $0 + $1.totalSeconds }, seconds)
        }
    }

    /// With a gauge a 10 s rest after 10 s pulls is 20 s for each hand, and on top of that only
    /// the moment it takes to let go and load the edge, twice.
    func testWithAGaugeTheOtherHandPullsAsSoonAsTheFirstLetsGo() {
        for rest in [10, 20] {
            var session = SessionDriver(rounds(rest: rest))
            session.send(.start)
            var ended: [Side: Double] = [:]
            for pull in 0..<6 {
                let side = session.runner.currentSlot!.side, armed = session.now
                session.pull()
                if let last = ended[side] {
                    XCTAssertEqual(armed + taking - last, 10 + Double(rest) + 2 * handover, accuracy: 1e-9, "pull \(pull)")
                }
                ended[side] = session.now
                if pull < 5 { XCTAssertEqual(session.runner.phase, .releasing(slot: pull), "LET GO first") }
                session.letGo()
                if pull.isMultiple(of: 2) {
                    XCTAssertEqual(session.runner.phase, .armed(slot: pull + 1))
                } else {
                    session.wait(Double(rest))
                }
            }
            XCTAssertTrue(session.runner.isFinished)
        }
    }

    func testWithoutAGaugeEachHandRestsThirtyFiveSeconds() {
        for first in [Side.left, .right] {
            var session = SessionDriver(rounds(first: first), timerOnly: true)
            session.send(.start)
            var ended: [Side: Double] = [:], rested: [Double] = []
            while !session.runner.isFinished, session.now < 300 {
                let seen = session.cues.count
                session.wait(0.25)
                for cue in session.cues[seen...] {
                    if case .repEnded = cue { ended[session.runner.results.last!.side] = session.now }
                    if cue == .repStarted, let last = ended[session.runner.currentSlot!.side] {
                        rested.append(session.now - last)
                    }
                }
            }
            XCTAssertEqual(rested, [35, 35, 35, 35], "\(first) first")
            XCTAssertEqual(session.runner.results.map(\.side), Array(repeating: [first, first.other], count: 3).flatMap { $0 })
            XCTAssertEqual(session.now, 115, "60 s of holds, three switches and two rests")
        }
    }

    func testTheModeSurvivesAShareCodeAndAStoredPlan() throws {
        let plan = rounds()
        let data = try XCTUnwrap(BlobCodec.encode(plan))
        XCTAssertTrue(String(decoding: data, as: UTF8.self).contains(#""handMode":"alternateRounds""#))
        XCTAssertEqual(BlobCodec.decode(SessionPlan.self, from: data)?.handMode, .alternateRounds)
    }

    // MARK: - The switch, and a skipped first pull

    func testTheSwitchIsOnlyTheGapBetweenTheTwoHandsWithoutAGauge() {
        func isResting(_ session: SessionDriver) -> Bool {
            if case .resting = session.runner.phase { true } else { false }
        }
        var session = SessionDriver(rounds(perSide: 2, sets: 2), timerOnly: true)
        session.send(.start)
        var seen: [Bool] = []
        for pull in 0..<7 {
            while !isResting(session), session.now < 600 {
                XCTAssertFalse(session.runner.isHandSwitch)
                session.wait(0.25)
            }
            seen.append(session.runner.isHandSwitch)
            XCTAssertEqual(session.runner.countdownTotalSeconds, pull == 3 ? 60 : seen[pull] ? 5 : 20)
            session.send(.pause)
            XCTAssertEqual(session.runner.isHandSwitch, seen[pull], "a pause keeps the card it was on")
            session.send(.resume)
            while isResting(session) { session.wait(0.25) }
        }
        XCTAssertEqual(seen, [true, false, true, false, true, false, true])
    }

    func testWithAGaugeThereIsNoSwitch() {
        var session = SessionDriver(rounds(perSide: 2, sets: 2))
        session.send(.start)
        for pull in 0..<7 {
            session.pull()
            XCTAssertEqual(session.runner.phase, .releasing(slot: pull))
            session.letGo()
            XCTAssertFalse(session.runner.isHandSwitch)
            XCTAssertEqual(session.runner.phase, pull.isMultiple(of: 2) ? .armed(slot: pull + 1) : .resting(slot: pull))
            session.wait(60)
        }
    }

    func testASkippedFirstPullIsFollowedByTheFullRest() {
        // Skipped while it was running, and let go.
        var session = SessionDriver(rounds())
        session.send(.start)
        session.hold(20, for: 4)
        session.letGo()
        session.send(.skipRep)
        XCTAssertEqual(session.runner.phase, .resting(slot: 0))
        XCTAssertEqual(session.runner.secondsRemaining(at: session.now), 20)
        XCTAssertEqual(session.runner.countdownTotalSeconds, 20)
        XCTAssertFalse(session.runner.isHandSwitch)
        session.wait(19.75)
        XCTAssertEqual(session.runner.phase, .resting(slot: 0))
        session.wait(0.25)
        XCTAssertEqual(session.runner.phase, .armed(slot: 1))
    }

    func testTheFullRestAlsoFollowsASkipFromLetGoAndALostLink() {
        for loseLink in [false, true] {
            var session = SessionDriver(rounds())
            session.send(.start)
            session.pull(); session.letGo()
            session.pull()
            XCTAssertEqual(session.runner.phase, .releasing(slot: 1))
            session.send(.skipRep)
            XCTAssertEqual(session.runner.phase, .releasing(slot: 2), "still on the edge")
            if loseLink { session.send(.connectionLost) } else { session.letGo() }
            XCTAssertEqual(session.runner.phase, .resting(slot: 2))
            XCTAssertEqual(session.runner.secondsRemaining(at: session.now), 20)
            XCTAssertFalse(session.runner.isHandSwitch)
        }
    }

    func testASkippedSecondPullIsFollowedByTheRestAsUsual() {
        var session = SessionDriver(rounds())
        session.send(.start)
        session.pull(); session.letGo()
        session.send(.skipRep)
        XCTAssertEqual(session.runner.phase, .resting(slot: 1))
        XCTAssertEqual(session.runner.countdownTotalSeconds, 20)
    }

    // MARK: - How recovered a hand is

    func testBothHandsAreFullUntilTheirFirstPull() {
        var session = SessionDriver(rounds(leadIn: 5))
        assertFill(session, left: 1, right: 1, "connecting")
        session.send(.start)
        assertFill(session, left: 1, right: 1, "lead-in")
        session.wait(5)
        assertFill(session, left: 1, right: 1, "armed")
    }

    func testOneRoundOfEmptyingAndRefilling() {
        var session = SessionDriver(rounds())
        session.send(.start)
        session.hold(20, for: 5)
        assertFill(session, left: 1, right: 1, "left pulling, right not started")
        session.sample(0.2)
        assertFill(session, left: 1, right: 1, "slipped: by phase, not by force")
        session.pull()
        XCTAssertEqual(session.runner.phase, .releasing(slot: 0))
        assertFill(session, left: 1, right: 1, "let go")

        session.letGo()
        XCTAssertEqual(session.runner.phase, .armed(slot: 1))
        assertFill(session, left: 0, right: 1, "right armed")

        session.pull()
        assertFill(session, left: (10 + taking) / 30, right: 1, "right at let go")
        session.letGo()
        assertFill(session, left: (10 + handover) / 30, right: 0, "the rest starts")
        session.wait(10)
        assertFill(session, left: (20 + handover) / 30, right: 10 / 30)
        session.wait(10)
        assertFill(session, left: 1, right: 20 / 30, "left armed")

        session.pull(); session.letGo()
        assertFill(session, left: 0, right: 1, "right armed again")
    }

    /// However long somebody takes to load the right hand, the left one is resting.
    func testTheUnloadedHandGoesOnRestingWhileTheOtherIsAwaited() {
        var session = SessionDriver(rounds())
        session.send(.start)
        session.pull(); session.letGo()
        guard case .armed = session.runner.phase else { return XCTFail("the right hand is awaited") }
        session.wait(12)
        assertFill(session, left: 12 / 30, right: 1)
        session.send(.pause)
        session.wait(9)
        assertFill(session, left: 12 / 30, right: 1, "only Pause stops it")
        session.send(.resume)
        session.wait(3)
        assertFill(session, left: 15 / 30, right: 1)
        session.wait(60)
        assertFill(session, left: 1, right: 1, "rested enough, however late the pull")

        session.pull()
        assertFill(session, left: 1, right: 1)
        session.letGo()
        XCTAssertEqual(session.runner.secondsRemaining(at: session.now), 20, "the rest is still the one typed")
        assertFill(session, left: 1, right: 0)
        session.wait(20)
        session.pull(); session.letGo()
        assertFill(session, left: 0, right: 1, "and the next round starts over")
    }

    func testItAlsoRestsWhileTheOtherSlipsHoldsOnOrLosesTheGauge() {
        var session = SessionDriver(rounds())
        session.send(.start)
        session.pull(); session.letGo()
        session.hold(20, for: 2)
        let before = session.recovery(.left)
        session.sample(0.2)
        session.wait(3)
        XCTAssertEqual(session.recovery(.left), before + 3 / 30, accuracy: 1e-6, "slipped")
        session.send(.connectionLost)
        session.wait(2)
        XCTAssertEqual(session.recovery(.left), before + 5 / 30, accuracy: 1e-6, "no gauge")
        session.send(.connectionRestored)
        session.pull()
        let atLetGo = session.recovery(.left)
        session.hold(20, for: 4)
        XCTAssertEqual(session.recovery(.left), atLetGo + 4 / 30, accuracy: 1e-6, "still on the edge at LET GO")
        XCTAssertEqual(session.recovery(.right), 1)
    }

    func testTheOtherHandsHoldCountsBySecondsHeld() {
        var session = SessionDriver(rounds())
        session.send(.start)
        session.pull(); session.letGo()
        while session.runner.heldSeconds < 4 { session.sample(20) }
        let held = session.runner.heldSeconds
        assertFill(session, left: (taking + held) / 30, right: 1)
        session.send(.pause)
        session.wait(9)
        assertFill(session, left: (taking + held) / 30, right: 1, "paused")
    }

    func testAPausedRestReadsAgainstThePause() {
        var session = SessionDriver(rounds())
        session.send(.start)
        session.pull(); session.letGo()
        session.pull(); session.letGo(); session.wait(4)
        session.send(.pause)
        session.wait(60)
        assertFill(session, left: (14 + handover) / 30, right: 4 / 30)
        session.send(.resume)
        session.wait(1)
        assertFill(session, left: (15 + handover) / 30, right: 5 / 30)
    }

    func testAHandWithNothingLeftIsEmpty() {
        var session = SessionDriver(rounds(perSide: 1))
        session.send(.start)
        session.pull(); session.letGo()
        assertFill(session, left: 0, right: 1)
        session.hold(20, for: 5)
        assertFill(session, left: 0, right: 1, "it stays empty")
        session.pull()
        XCTAssertTrue(session.runner.isFinished)
        assertFill(session, left: 0, right: 0)
        XCTAssertEqual(session.runner.handGrip(.left), grips[0], "and keeps the grip it held")
    }

    /// 60 s with a 5 s lead-in counts as 60: left 10 + 60, right 60 + 10.
    func testASetBreakCountsOnceWithItsLeadIn() {
        var session = SessionDriver(rounds(perSide: 1, sets: 2, leadIn: 5))
        session.send(.start); session.wait(5)
        session.pull(); session.letGo()
        session.pull(); session.letGo()
        assertFill(session, left: (10 + handover) / 70, right: 0, "the break starts")
        session.wait(55)
        XCTAssertEqual(session.runner.phase, .leadIn(slot: 2))
        assertFill(session, left: (65 + handover) / 70, right: 55 / 70, "into its lead-in without a jump")
        session.wait(5)
        assertFill(session, left: 1, right: 60 / 70)
    }

    /// Left skipped before its second pull: from its first pull to its third are 10 + 20,
    /// the FULL rest of 20 after the skip, 10 + 20. Its own skipped hold is not rest.
    func testAPullSkippedBeforeItStartedDoesNotEmptyTheHand() {
        var session = SessionDriver(rounds())
        session.send(.start)
        session.pull(); session.letGo()
        session.pull(); session.letGo(); session.wait(20)
        assertFill(session, left: 1, right: 20 / 30)
        session.send(.skipRep)
        XCTAssertEqual(session.runner.phase, .resting(slot: 2))
        assertFill(session, left: (30 + handover) / 80, right: 30 / 50, "a skip may move the level")
        session.wait(20)
        assertFill(session, left: (50 + handover) / 80, right: 1)
    }

    func testAPullSkippedAfterItStartedDoesEmptyTheHand() {
        var session = SessionDriver(rounds())
        session.send(.start)
        session.hold(20, for: 4)
        session.letGo()
        assertFill(session, left: 1, right: 1, "slipped")
        session.send(.skipRep)
        assertFill(session, left: 0, right: 1)
        session.wait(20)
        assertFill(session, left: 20 / 50, right: 1, "20 + 10 + 20 from there to its next pull")
    }

    func testAHandStillGrippingWhenItsCountdownStartsIsResting() {
        var plan = rounds()
        plan.waitForReleaseBeforeRest = false
        var session = SessionDriver(plan)
        session.send(.start)
        session.pull(); session.letGo()
        session.pull()
        XCTAssertEqual(session.runner.phase, .resting(slot: 1))
        session.sample(20)
        assertFill(session, left: (10 + handover) / 30, right: 0.03125 / 30)
    }

    /// Skip set runs through every pull it skips, and the hand rests across all of it.
    func testSkipSetLeavesTheLeadInStillToRest() {
        var session = SessionDriver(rounds(perSide: 2, sets: 2, leadIn: 5))
        session.send(.start); session.wait(5)
        session.hold(20, for: 4)
        session.send(.skipSet)
        XCTAssertEqual(session.runner.phase, .leadIn(slot: 4))
        // 20 + 10 + 20 + 20 + 10 + 60: both first pulls count as skipped.
        assertFill(session, left: 135 / 140, right: 1)
        session.wait(5)
        assertFill(session, left: 1, right: 1)
    }

    func testAfterASkipAtLetGoTheFillAndTheGripStayWithTheHandOnTheEdge() {
        var session = SessionDriver(rounds(perSide: 1, sets: 2))
        session.send(.start)
        session.pull(); session.letGo()
        session.pull()
        session.send(.skipRep)
        XCTAssertEqual(session.runner.phase, .releasing(slot: 2), "the left hand's pull was skipped")
        XCTAssertEqual(session.recovery(.right), 1, "but it is the right hand on the edge")
        XCTAssertEqual(session.runner.handGrip(.right), grips[0], "still on the first set's grip")
        XCTAssertEqual(session.recovery(.left), 0, "the left hand has nothing left")
        session.letGo()
        // 60 + 10 + 20 from its first pull to its second, of which only the 20 are to come.
        XCTAssertEqual(session.recovery(.right), 70 / 90, accuracy: 1e-6)
        XCTAssertEqual(session.runner.handGrip(.right), grips[1])
    }

    /// Without a gauge, all the way through: a hand never goes down except when it lets go.
    func testTheFillOnlyEverRisesUntilTheHandLetsGo() {
        for first in [Side.left, .right] {
            var session = SessionDriver(rounds(sets: 2, leadIn: 5, first: first), timerOnly: true)
            session.send(.start)
            var before = [Side.left: session.recovery(.left), .right: session.recovery(.right)]
            for _ in 0..<2000 where !session.runner.isFinished {
                let recorded = session.runner.results.count
                session.wait(0.25)
                for side in [Side.left, .right] {
                    let fill = session.recovery(side)
                    let letGo = session.runner.results.count > recorded && session.runner.results.last?.side == side
                    if letGo { XCTAssertEqual(fill, 0) } else { XCTAssertGreaterThanOrEqual(fill, before[side]! - 1e-9) }
                    before[side] = fill
                    if case .working = session.runner.phase, session.runner.currentSlot?.side == side {
                        XCTAssertEqual(fill, 1)
                    }
                }
            }
            XCTAssertTrue(session.runner.isFinished)
        }
    }

    func testOtherModesHaveNoHandsToFill() {
        for mode in HandMode.allCases where mode != .alternateRounds {
            var session = SessionDriver(rounds(mode: mode))
            session.send(.start)
            session.pull(); session.letGo()
            XCTAssertNil(session.runner.handRecovery(.left, at: session.now), "\(mode)")
            XCTAssertNil(session.runner.handGrip(.left), "\(mode)")
            XCTAssertFalse(session.runner.isHandSwitch, "\(mode)")
        }
    }

    // MARK: - The grip on each hand

    func testEachHandShowsItsOwnNextGrip() {
        var session = SessionDriver(rounds(perSide: 1, sets: 2))
        func hands() -> [GripSpec?] { [session.runner.handGrip(.left), session.runner.handGrip(.right)] }
        XCTAssertEqual(hands(), [grips[0], grips[0]], "connecting")
        session.send(.start)
        session.pull()
        XCTAssertEqual(hands(), [grips[0], grips[0]], "left is holding it")
        session.letGo()
        XCTAssertEqual(hands(), [grips[1], grips[0]], "left's next pull is in the second set")
        session.pull()
        XCTAssertEqual(hands(), [grips[1], grips[0]], "right is still holding it")
        session.letGo()
        XCTAssertEqual(hands(), [grips[1], grips[1]], "in the break both show the next set")
        session.send(.pause)
        XCTAssertEqual(hands(), [grips[1], grips[1]])
    }

    // MARK: - The word and the colour

    func testTheSwitchHasItsOwnWordAndTheWatchTurnsOrange() {
        func word(_ phase: RunnerPhase, isSetBreak: Bool = false, isHandSwitch: Bool) -> String {
            RunnerPromptWords.word(phase: phase, side: .right, isConnected: true, timerOnly: false,
                                   isDropped: false, isOverTarget: false, isSetBreak: isSetBreak,
                                   isHandSwitch: isHandSwitch)
        }
        func mood(_ phase: RunnerPhase, isHandSwitch: Bool, linkIsDown: Bool = false) -> WatchFaceMood {
            WatchFaceMood.resolve(phase: phase, isDropped: false, isOverTarget: false, linkIsDown: linkIsDown,
                                  gripChangesNext: false, newGrip: false, isHandSwitch: isHandSwitch)
        }
        let rest = RunnerPhase.resting(slot: 0)
        XCTAssertEqual(word(rest, isHandSwitch: true), String(localized: "SWITCH"))
        XCTAssertEqual(word(rest, isHandSwitch: false), String(localized: "REST"))
        XCTAssertEqual(word(rest, isSetBreak: true, isHandSwitch: false), String(localized: "SET BREAK"))
        XCTAssertEqual(word(.paused(before: rest), isHandSwitch: true), String(localized: "PAUSED"))
        XCTAssertEqual(mood(rest, isHandSwitch: true), .newGrip)
        XCTAssertEqual(mood(rest, isHandSwitch: false), .rest)
        XCTAssertEqual(mood(.paused(before: rest), isHandSwitch: true), .paused)
        XCTAssertEqual(mood(rest, isHandSwitch: true, linkIsDown: true), .linkDown)
    }
}
