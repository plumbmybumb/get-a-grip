// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest
@testable import Doigt

/// `HandMode.alternateRounds`: the hands swap every pull and each has a rest of its own, which
/// starts when that hand lets go and runs on whatever the other hand does. The timing, and how
/// rested each hand reads.
final class RestPerHandTests: XCTestCase {

    /// 10 s holds and 20 s of rest for each hand.
    private func plan(perSide: Int = 3, sets: Int = 1, hold: Int = 10, rest: Int = 20,
                      setBreak: Int = 60, leadIn: Int = 0, first: Side = .left,
                      mode: HandMode = .alternateRounds) -> SessionPlan {
        SessionPlan(sets: (0..<sets).map { SetPlan(grip: grips[$0 % 2], repsPerSide: perSide) },
                    handMode: mode, startingHand: first, holdSeconds: hold, restSeconds: rest,
                    setBreakSeconds: setBreak, leadInSeconds: leadIn)
    }

    private let grips = [GripSpec(edgeMM: 20), GripSpec(edgeMM: 15, fingers: .frontTwo)]

    /// What the driver takes to load the edge, and then to let go of it.
    private let taking = 0.15625, lettingGo = 0.03125

    private func started(_ plan: SessionPlan, timerOnly: Bool = false) -> SessionDriver {
        var session = SessionDriver(plan, timerOnly: timerOnly)
        session.send(.start)
        return session
    }

    private func assertFill(_ session: SessionDriver, left: Double, right: Double,
                            _ message: String = "", line: UInt = #line) {
        XCTAssertEqual(session.recovery(.left), left, accuracy: 1e-6, "left \(message)", line: line)
        XCTAssertEqual(session.recovery(.right), right, accuracy: 1e-6, "right \(message)", line: line)
    }

    private func assertRest(_ session: SessionDriver, _ seconds: Double, after slot: Int,
                            _ message: String = "", line: UInt = #line) {
        XCTAssertEqual(session.runner.phase, .resting(slot: slot), message, line: line)
        XCTAssertEqual(session.runner.countdownRemainingInterval(at: session.now) ?? -1, seconds, accuracy: 1e-6,
                       message, line: line)
    }

    private func gaps(_ plan: SessionPlan, set: Int = 0, reps: Int, timerOnly: Bool = false) -> [Int] {
        (0..<reps).map { PlanMath.gapAfter(rep: $0, set: set, plan: plan, timerOnly: timerOnly) }
    }

    // MARK: - What the climber sees

    /// The right hand's pull is rest for the left one, so 20 s of rest is a 10 s wait.
    func testTheOtherHandsPullCountsAsRest() {
        var session = started(plan())
        session.pull()
        XCTAssertEqual(session.runner.phase, .releasing(slot: 0), "LET GO first")
        session.letGo()
        XCTAssertEqual(session.runner.phase, .armed(slot: 1), "right has not pulled yet, so it is rested")
        session.pull(); session.letGo()
        assertRest(session, 10 - taking - lettingGo, after: 1)
        XCTAssertEqual(session.runner.secondsRemaining(at: session.now), 10)
        XCTAssertEqual(session.runner.countdownTotalSeconds, 10)
        XCTAssertFalse(session.runner.isHandSwitch)
    }

    /// However long one hand is on the edge or awaited, the other is owed 20 s and no more.
    func testALongerPullLeavesTheOtherHandLessToWait() {
        for (busy, left) in [(12.0, 8.0), (15, 5), (19, 1), (19.25, 0.75), (19.75, 0), (20, 0), (45, 0)] {
            var session = started(plan())
            session.pull(); session.letGo()
            let letGo = session.now
            session.pull()
            while session.now - letGo < busy - lettingGo { session.sample(20) }
            session.letGo()
            if left > 0 {
                assertRest(session, left, after: 1, "\(busy) s")
            } else {
                XCTAssertEqual(session.runner.phase, .armed(slot: 2), "\(busy) s: rested, so straight on")
            }
        }
    }

    /// And over a whole session, however uneven the pulls are.
    func testAHandNeverPullsBeforeItsOwnRestIsOver() {
        var session = started(plan(perSide: 5, rest: 25))
        var letGo: [Side: Double] = [:]
        for pull in 0..<10 {
            let side = session.runner.currentSlot!.side
            if let last = letGo[side] {
                XCTAssertGreaterThanOrEqual(session.now - last, 24.5, "pull \(pull)")
            }
            session.wait([0, 3, 0.5, 7][pull % 4])
            session.pull()
            session.hold(20, for: [0, 2, 6][pull % 3])
            session.letGo()
            letGo[side] = session.now
            while case .resting = session.runner.phase { session.wait(0.25) }
        }
        XCTAssertTrue(session.runner.isFinished)
    }

    /// With nothing in the way each hand rests exactly what was typed.
    func testEachHandRestsWhatWasTyped() {
        for rest in [15, 20, 30] {
            var session = started(plan(rest: rest))
            var letGo: [Side: Double] = [:]
            for pull in 0..<6 {
                let side = session.runner.currentSlot!.side
                if let last = letGo[side] {
                    let extra = pull.isMultiple(of: 2) ? 0 : 2 * (taking + lettingGo)
                    XCTAssertEqual(session.now - last, Double(rest), accuracy: 0.25 + extra, "rest \(rest), pull \(pull)")
                }
                session.pull(); session.letGo()
                letGo[side] = session.now
                while case .resting = session.runner.phase { session.wait(0.25) }
            }
            XCTAssertTrue(session.runner.isFinished)
        }
    }

    /// A rest no longer than the other hand's pull is over by the time it is needed.
    func testARestShorterThanThePullNeedsNoCountdown() {
        for rest in [0, 5, 10] {
            var session = started(plan(rest: rest))
            for pull in 0..<6 {
                XCTAssertEqual(session.runner.phase, .armed(slot: pull), "rest \(rest)")
                session.pull()
                if pull < 5 { XCTAssertEqual(session.runner.phase, .releasing(slot: pull), "LET GO first") }
                session.letGo()
            }
            XCTAssertTrue(session.runner.isFinished)
            XCTAssertFalse(session.cues.contains { if case .restTick = $0 { true } else { false } })
        }
    }

    func testASetsOwnRestIsThatSetsRestPerHand() {
        var own = plan(perSide: 2)
        own.sets[0].restSeconds = 90
        XCTAssertEqual(gaps(own, reps: 3), [0, 80, 0])
        var session = started(own)
        session.pull(); session.letGo(); session.pull(); session.letGo()
        assertRest(session, 80 - taking - lettingGo, after: 1)
    }

    // MARK: - Pause, a lost gauge and skipping

    func testOnlyPauseStopsAHandsRest() {
        var session = started(plan())
        session.pull(); session.letGo()
        session.wait(6)
        assertFill(session, left: 6 / 20, right: 1, "while the right hand is awaited")
        session.hold(20, for: 2)
        session.sample(0.2)
        session.wait(2)
        assertFill(session, left: (10 + lettingGo) / 20, right: 1, "while it has slipped")
        session.send(.connectionLost)
        session.wait(2)
        session.send(.connectionRestored)
        assertFill(session, left: (12 + lettingGo) / 20, right: 1, "while the gauge is gone")
        session.send(.pause)
        session.wait(60)
        assertFill(session, left: (12 + lettingGo) / 20, right: 1, "paused")
        session.send(.resume)
        session.wait(1)
        assertFill(session, left: (13 + lettingGo) / 20, right: 1)
        session.wait(30)
        assertFill(session, left: 1, right: 1, "rested")
        session.pull(); session.letGo()
        XCTAssertEqual(session.runner.phase, .armed(slot: 2))
    }

    func testAPausedRestGoesOnWhereItWas() {
        var session = started(plan())
        session.pull(); session.letGo(); session.pull(); session.letGo()
        session.wait(4)
        session.send(.pause)
        session.wait(60)
        let left = 14 + taking + lettingGo
        assertFill(session, left: left / 20, right: 4 / 20)
        session.send(.resume)
        assertRest(session, 20 - left, after: 1)
        session.wait(1)
        assertFill(session, left: (left + 1) / 20, right: 5 / 20)
    }

    func testLosingTheGaugeAtLetGoStartsThatHandsRest() {
        var session = started(plan())
        session.pull(); session.letGo(); session.pull()
        XCTAssertEqual(session.runner.phase, .releasing(slot: 1))
        session.send(.connectionLost)
        assertRest(session, 10 - taking, after: 1)
        XCTAssertEqual(session.recovery(.right), 0)
    }

    /// Back with the load still on: the hand never let go, so its rest starts when it does.
    func testAHandFoundStillOnTheEdgeStartsItsRestWhenItLetsGo() {
        var session = started(plan())
        session.pull()
        session.send(.connectionLost)
        XCTAssertEqual(session.runner.phase, .armed(slot: 1))
        session.wait(4)
        session.send(.connectionRestored)
        session.hold(20, for: 2)
        XCTAssertEqual(session.runner.phase, .releasing(slot: 0))
        session.letGo()
        assertFill(session, left: 0, right: 1)
        session.pull(); session.letGo()
        assertRest(session, 10 - taking - lettingGo, after: 1)
    }

    /// "Start the rest when I let go" is off and the other hand is nearly rested: whatever
    /// counts down is shorter than coming off the edge, so its pull waits for that.
    func testAPullNeverStartsOnTheOtherHandsLoad() {
        for rest in [12, 15, 20] {
            var fixed = plan(rest: rest)
            fixed.waitForReleaseBeforeRest = false
            var session = started(fixed)
            session.pull(); session.letGo(); session.wait(Double(rest) - 11)
            session.pull()
            XCTAssertEqual(session.runner.phase, .resting(slot: 1), "\(rest)")
            for _ in 0..<96 { session.sample(20); session.send(.tick) }
            XCTAssertEqual(session.runner.phase, .releasing(slot: 1), "\(rest)")
            XCTAssertEqual(session.runner.results.count, 2, "\(rest)")
            session.letGo()
            XCTAssertEqual(session.runner.phase, .armed(slot: 2), "\(rest)")
            session.pull(12)
            XCTAssertEqual(session.runner.results[2].peakKg, 12, "\(rest)")
        }
    }

    /// The same with the gauge gone at LET GO: nobody saw the hand come off.
    func testAPullNeverStartsOnALoadFromBeforeTheLinkWent() {
        var session = started(plan(rest: 12))
        session.pull(); session.letGo(); session.wait(1)
        session.pull()
        XCTAssertEqual(session.runner.phase, .releasing(slot: 1))
        session.send(.connectionLost)
        XCTAssertEqual(session.runner.phase, .resting(slot: 1))
        session.wait(2)
        XCTAssertEqual(session.runner.phase, .armed(slot: 2))
        session.send(.connectionRestored)
        session.hold(20, for: 1)
        XCTAssertEqual(session.runner.phase, .releasing(slot: 1))
        session.letGo()
        XCTAssertEqual(session.runner.phase, .armed(slot: 2))
        assertFill(session, left: 1, right: 0)
    }

    /// A hand that was only asked to pull has nothing to rest from.
    func testALostLinkNeverEmptiesAHandThatHasNotPulled() {
        var session = started(plan())
        session.pull(); session.letGo(); session.wait(20)
        XCTAssertEqual(session.runner.phase, .armed(slot: 1))
        session.send(.connectionLost)
        session.send(.skipRep)
        session.send(.connectionRestored)
        session.hold(20, for: 1)
        session.letGo()
        XCTAssertEqual(session.runner.phase, .armed(slot: 2))
        assertFill(session, left: 1, right: 1)
    }

    /// With no break and no lead-in, the next grip is announced before the pull ends, but only
    /// if its hand will really be rested by then.
    func testTheNextGripIsAnnouncedEarlyOnlyWhenNothingWillCountDown() {
        for (late, announced) in [(0.0, false), (15, true)] {
            var session = started(plan(perSide: 1, sets: 2, setBreak: 0))
            session.pull(); session.letGo(); session.wait(late)
            session.hold(20, for: 6)
            XCTAssertNil(session.runner.upcomingGrip)
            session.hold(20, for: 2)
            XCTAssertEqual(session.runner.upcomingGrip, announced ? grips[1] : nil, "\(late) s late")
        }
    }

    /// Skipping a pull that never started changes nothing about what a hand has rested.
    func testASkippedPullLeavesEachHandWithItsOwnRest() {
        // Right skipped 3 s after left let go: left still needs its 17.
        var session = started(plan())
        session.pull(); session.letGo(); session.wait(3)
        session.send(.skipRep)
        assertRest(session, 17, after: 1)
        // Left skipped too, so right is next, and it has not pulled at all.
        session.wait(2)
        session.send(.skipRep)
        XCTAssertEqual(session.runner.phase, .armed(slot: 3))
        assertFill(session, left: 5 / 20, right: 1)
    }

    func testAPullSkippedHalfwayStartsThatHandsRest() {
        var session = started(plan())
        session.hold(20, for: 4)
        session.letGo()
        assertFill(session, left: 1, right: 1, "slipped: by phase, not by force")
        session.send(.skipRep)
        XCTAssertEqual(session.runner.phase, .armed(slot: 1), "right is rested")
        assertFill(session, left: 0, right: 1)
    }

    func testSkippingFromLetGoOwesTheHandOnTheEdgeItsWholeRest() {
        var session = started(plan())
        session.pull(); session.letGo(); session.pull()
        session.send(.skipRep)
        XCTAssertEqual(session.runner.phase, .releasing(slot: 2), "left's pull skipped, right still on the edge")
        XCTAssertEqual(session.runner.handOnEdge, .right)
        session.letGo()
        assertRest(session, 20, after: 2)
    }

    func testSkipSetOwesNoRest() {
        var session = started(plan(perSide: 2, sets: 2, leadIn: 5))
        session.wait(5)
        session.hold(20, for: 4)
        session.letGo()
        session.send(.skipSet)
        XCTAssertEqual(session.runner.phase, .leadIn(slot: 4))
        assertFill(session, left: 0, right: 1)
        session.wait(5)
        XCTAssertEqual(session.runner.phase, .armed(slot: 4))
        assertFill(session, left: 5 / 20, right: 1)
    }

    // MARK: - Between sets

    /// The break is the one typed, its lead-in inside it, and the hands are rested long before.
    func testASetBreakRunsItsOwnLength() {
        var session = started(plan(perSide: 1, sets: 2, leadIn: 5))
        session.wait(5)
        session.pull(); session.letGo(); session.pull(); session.letGo()
        XCTAssertTrue(session.runner.isSetBreak)
        XCTAssertEqual(session.runner.secondsRemaining(at: session.now), 60)
        session.wait(20)
        assertFill(session, left: 1, right: 1)
        session.wait(35)
        XCTAssertEqual(session.runner.phase, .leadIn(slot: 2))
        XCTAssertEqual(session.runner.countdownTotalSeconds, 60)
        session.wait(5)
        XCTAssertEqual(session.runner.phase, .armed(slot: 2))
    }

    /// A break too short for the hand that starts the next set waits for that hand.
    func testABreakShorterThanTheRestWaitsForTheHand() {
        for (leadIn, setBreak) in [(0, 0), (0, 3), (5, 3), (5, 0)] {
            let short = plan(perSide: 1, sets: 2, rest: 30, setBreak: setBreak, leadIn: leadIn)
            var session = started(short)
            session.wait(Double(leadIn))
            session.pull(); session.letGo()
            let letGo = session.now
            session.pull(); session.letGo()
            let total = session.runner.countdownTotalSeconds
            XCTAssertEqual(total, 20, "\(leadIn), \(setBreak)")
            while session.runner.phase.isCountingDown {
                XCTAssertEqual(session.runner.countdownTotalSeconds, total, "one countdown")
                session.wait(0.25)
            }
            XCTAssertEqual(session.now - letGo, 30, accuracy: 0.25)
            XCTAssertEqual(PlanMath.sequence(for: short)[1].restAfter, 20 - leadIn)
            XCTAssertEqual(gaps(short, reps: 2), [0, 20])
        }
    }

    // MARK: - Without a gauge

    /// The next pull starts by itself there, so the hands always get 5 s to swap.
    func testWithoutAGaugeTheHandsGetFiveSecondsToSwap() {
        // rest: the waits, and which of them are no longer than a swap.
        for (rest, waits, swaps) in [(30, [5, 15, 5, 15, 5], [true, false, true, false, true]),
                                     (20, [5, 5, 5, 5, 5], [true, true, true, true, true]),
                                     (12, [5, 5, 5, 5, 5], [true, true, true, true, true]),
                                     (3, [3, 3, 3, 3, 3], [true, true, true, true, true]),
                                     (0, [], [])] {
            var session = started(plan(rest: rest), timerOnly: true)
            var seen: [Int] = [], swapped: [Bool] = []
            var last: RunnerPhase?
            while !session.runner.isFinished, session.now < 600 {
                if session.runner.phase != last, case .resting = session.runner.phase {
                    seen.append(session.runner.countdownTotalSeconds ?? -1)
                    swapped.append(session.runner.isHandSwitch)
                    session.send(.pause)
                    XCTAssertEqual(session.runner.isHandSwitch, swapped.last, "a pause keeps the card it was on")
                    session.send(.resume)
                }
                last = session.runner.phase
                session.wait(0.25)
            }
            XCTAssertEqual(seen, waits, "rest \(rest)")
            XCTAssertEqual(swapped, swaps, "rest \(rest)")
            XCTAssertEqual(session.now, Double(PlanMath.totalSeconds(plan(rest: rest), timerOnly: true)))
        }
    }

    func testWithAGaugeThereIsNoSwap() {
        var session = started(plan(perSide: 2, sets: 2, rest: 5))
        for pull in 0..<7 {
            session.pull(); session.letGo()
            XCTAssertFalse(session.runner.isHandSwitch)
            XCTAssertEqual(session.runner.phase, pull == 3 ? .resting(slot: 3) : .armed(slot: pull + 1))
            session.wait(60)
        }
    }

    // MARK: - What the routine says it takes

    func testTheRoutinesOwnNumbers() {
        // 10 on, 20 of rest per hand, six per side: a round is 30 s, and the last one 20.
        let six = plan(perSide: 6)
        for (timerOnly, seconds) in [(false, 170), (true, 175)] {
            XCTAssertEqual(PlanMath.setSeconds(six.sets[0], in: six, timerOnly: timerOnly), seconds)
            XCTAssertEqual(PlanMath.totalSeconds(six, timerOnly: timerOnly), seconds)
        }
        let two = plan(sets: 2, leadIn: 5)
        XCTAssertEqual(gaps(two, set: 0, reps: 6), [0, 10, 0, 10, 0, 60])
        XCTAssertEqual(gaps(two, set: 1, reps: 6), [0, 10, 0, 10, 0, 0])
        // Only what runs takes the lead-in out of the break.
        XCTAssertEqual(PlanMath.sequence(for: two).map(\.restAfter), [0, 10, 0, 10, 0, 55, 0, 10, 0, 10, 0, 0])
        // A hand's rest runs on into the next set, so it is told by the whole walk.
        var uneven = plan(perSide: 2, sets: 2, rest: 60, setBreak: 30)
        uneven.sets[1].holdSeconds = 5
        XCTAssertEqual(gaps(uneven, set: 0, reps: 4), [0, 50, 0, 50])
        XCTAssertEqual(gaps(uneven, set: 1, reps: 4), [5, 50, 5, 0])
        XCTAssertEqual(gaps(plan(perSide: 1, sets: 2, rest: 180, leadIn: 5), reps: 2), [0, 170], "longer than the break")
        XCTAssertEqual(PlanMath.gapAfter(rep: 6, set: 0, plan: two), 0, "no such pull")
        XCTAssertEqual(PlanMath.gapAfter(rep: 0, set: 2, plan: two), 0, "no such set")
        var emptied = plan(perSide: 1, sets: 3)
        emptied.sets[1].repsPerSide = 0
        XCTAssertEqual(PlanMath.gapAfter(rep: 1, set: 0, plan: emptied), 60)
        XCTAssertEqual(PlanMath.gapAfter(rep: 1, set: 1, plan: emptied), 0, "the emptied set is no set")
    }

    /// Uneven sets and breaks shorter than a rest: the second hand's rest runs on into the next
    /// set, and the time the routine states is still the time it takes.
    func testARestRunsOnIntoTheNextSet() {
        var uneven = plan(perSide: 1, sets: 3, rest: 40, setBreak: 0)
        uneven.sets[1].holdSeconds = 2
        XCTAssertEqual(PlanMath.sequence(for: uneven).map(\.restAfter), [0, 30, 8, 30, 0, 0])
        var runner = SessionRunner(plan: uneven, timerOnly: true)
        runner.handle(.start, at: 0)
        var second = 0
        while !runner.isFinished, second < 1000 { second += 1; runner.handle(.tick, at: Double(second)) }
        XCTAssertEqual(PlanMath.totalSeconds(uneven, timerOnly: true), second)
    }

    func testTheOtherHandModesKeepTheirTiming() {
        for mode in HandMode.allCases where mode != .alternateRounds {
            let other = plan(perSide: 4, sets: 2, leadIn: 5, mode: mode)
            let reps = PlanMath.repCount(other.sets[0], mode: mode)
            XCTAssertEqual(gaps(other, reps: reps), Array(repeating: 20, count: reps - 1) + [60], "\(mode)")
            XCTAssertEqual(PlanMath.setSeconds(other.sets[0], in: other), 5 + reps * 10 + (reps - 1) * 20, "\(mode)")
        }
    }

    func testTheModeSurvivesAShareCodeAndAStoredPlan() throws {
        let data = try XCTUnwrap(BlobCodec.encode(plan()))
        XCTAssertTrue(String(decoding: data, as: UTF8.self).contains(#""handMode":"alternateRounds""#))
        XCTAssertEqual(BlobCodec.decode(SessionPlan.self, from: data)?.handMode, .alternateRounds)
    }

    // MARK: - How rested a hand reads

    func testBothHandsAreFullUntilTheirFirstPull() {
        var session = SessionDriver(plan(leadIn: 5))
        assertFill(session, left: 1, right: 1, "connecting")
        session.send(.start)
        assertFill(session, left: 1, right: 1, "lead-in")
        session.wait(5)
        assertFill(session, left: 1, right: 1, "armed")
        session.hold(20, for: 5)
        assertFill(session, left: 1, right: 1, "pulling")
        session.pull()
        assertFill(session, left: 1, right: 1, "at LET GO")
        session.letGo()
        assertFill(session, left: 0, right: 1)
    }

    /// The last pull of a hand is followed by rest like any other.
    func testAHandThatIsDoneRefillsAndKeepsItsGrip() {
        var session = started(plan(perSide: 1))
        session.pull(); session.letGo(); session.wait(10)
        assertFill(session, left: 10 / 20, right: 1)
        XCTAssertEqual(session.runner.handGrip(.left), grips[0])
    }

    func testAHandStillGrippingWhenItsCountdownStartsIsResting() {
        var own = plan(rest: 30)
        own.waitForReleaseBeforeRest = false
        var session = started(own)
        session.pull(); session.letGo(); session.pull()
        XCTAssertEqual(session.runner.phase, .resting(slot: 1))
        session.hold(20, for: 3)
        XCTAssertEqual(session.recovery(.right), 3 / 30, accuracy: 1e-6)
    }

    /// Without a gauge, all the way through: a hand never goes down except when it lets go.
    func testTheFillOnlyEverRisesUntilTheHandLetsGo() {
        for first in [Side.left, .right] {
            var session = started(plan(sets: 2, leadIn: 5, first: first), timerOnly: true)
            var before = [Side.left: session.recovery(.left), .right: session.recovery(.right)]
            for _ in 0..<2000 where !session.runner.isFinished {
                let recorded = session.runner.results.count
                session.wait(0.25)
                for side in [Side.left, .right] {
                    let fill = session.recovery(side)
                    let letGo = session.runner.results.count > recorded && session.runner.results.last?.side == side
                    if letGo, !session.runner.isFinished {
                        XCTAssertEqual(fill, 0)
                    } else if !letGo {
                        XCTAssertGreaterThanOrEqual(fill, before[side]! - 1e-9)
                    }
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
            var session = SessionDriver(plan(mode: mode))
            session.send(.start)
            session.pull(); session.letGo()
            XCTAssertNil(session.runner.handRecovery(.left, at: session.now), "\(mode)")
            XCTAssertNil(session.runner.handGrip(.left), "\(mode)")
            XCTAssertFalse(session.runner.isHandSwitch, "\(mode)")
        }
    }

    // MARK: - The grip on each hand

    func testEachHandShowsItsOwnNextGrip() {
        var session = SessionDriver(plan(perSide: 1, sets: 2))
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
