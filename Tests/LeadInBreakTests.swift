// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 s0nia.

import XCTest
@testable import Doigt

/// The next set's lead-in counts down inside the break between sets, and the break's
/// clock counts down to the next set so the lead-in carries it on.
final class LeadInBreakTests: XCTestCase {

    private func plan(setBreak: Int, leadIn: Int, sets: Int = 3) -> SessionPlan {
        var plan = SessionPlan()
        plan.handMode = .bothHands
        plan.holdSeconds = 10
        plan.restSeconds = 20
        plan.setBreakSeconds = setBreak
        plan.leadInSeconds = leadIn
        plan.sets = (0..<sets).map { _ in SetPlan(repsPerSide: 2) }
        return plan
    }

    func testTheLeadInComesOutOfTheBreak() {
        let slots = PlanMath.sequence(for: plan(setBreak: 180, leadIn: 5))
        let breaks = slots.filter { $0.isLastOfSet }.map(\.restAfter)
        XCTAssertEqual(breaks, [175, 175, 0])
        XCTAssertEqual(slots.filter { $0.isFirstOfSet }.map(\.leadInBefore), [5, 5, 5])
    }

    func testALeadInLongerThanTheBreakRunsInFull() {
        let slots = PlanMath.sequence(for: plan(setBreak: 3, leadIn: 5))
        XCTAssertEqual(slots.filter { $0.isLastOfSet }.map(\.restAfter), [0, 0, 0])
        XCTAssertEqual(slots.filter { $0.isFirstOfSet }.map(\.leadInBefore), [5, 5, 5])
    }

    func testNoLeadInLeavesTheBreakWhole() {
        let slots = PlanMath.sequence(for: plan(setBreak: 60, leadIn: 0))
        XCTAssertEqual(slots.filter { $0.isLastOfSet }.map(\.restAfter), [60, 60, 0])
    }

    func testTheTotalMatchesTheSequence() {
        for (setBreak, leadIn) in [(180, 5), (3, 5), (60, 0), (0, 10)] {
            let p = plan(setBreak: setBreak, leadIn: leadIn)
            XCTAssertEqual(PlanMath.totalSeconds(p),
                           PlanMath.sequence(for: p).reduce(0) { $0 + $1.totalSeconds },
                           "\(setBreak)/\(leadIn)")
        }
        // 3 sets of (5 + 10 + 20 + 10) and two 175 s breaks.
        XCTAssertEqual(PlanMath.totalSeconds(plan(setBreak: 180, leadIn: 5)), 3 * 45 + 2 * 175)
    }

    // MARK: - The break's clock runs on into the lead-in

    private struct Reading { let resting: Bool; let leadIn: Bool; let setBreak: Bool; let seconds: Int? }

    /// A gauge-free session ticked every quarter second: the clock each tick shows, and
    /// every rest tick cue with whether it came from a set break.
    private func run(_ p: SessionPlan, until end: Double)
        -> (readings: [Reading], restTicks: [(setBreak: Bool, seconds: Int)]) {
        var runner = SessionRunner(plan: p, timerOnly: true)
        var readings: [Reading] = []
        var restTicks: [(setBreak: Bool, seconds: Int)] = []
        var t = 0.0
        var cues = runner.handle(.start, at: t)
        while t <= end {
            for case .restTick(let seconds) in cues {
                restTicks.append((runner.isSetBreak, seconds))
            }
            var resting = false, leadIn = false
            if case .resting = runner.phase { resting = true }
            if case .leadIn = runner.phase { leadIn = true }
            readings.append(Reading(resting: resting, leadIn: leadIn, setBreak: runner.isSetBreak,
                                    seconds: runner.secondsRemaining(at: t)))
            t += 0.25
            cues = runner.handle(.tick, at: t)
        }
        return (readings, restTicks)
    }

    /// Two sets of two 2 s pulls, 3 s between them, a 12 s break and a 4 s lead-in: the
    /// break rests 8 s.
    private func shortPlan(setBreak: Int = 12, leadIn: Int = 4) -> SessionPlan {
        var p = plan(setBreak: setBreak, leadIn: leadIn, sets: 2)
        p.holdSeconds = 2
        p.restSeconds = 3
        p.sets = [SetPlan(repsPerSide: 2), SetPlan(repsPerSide: 2)]
        return p
    }

    func testTheSetBreakCountsDownToTheNextSet() {
        let (readings, restTicks) = run(shortPlan(), until: 24)
        let breakClock = readings.filter { $0.resting && $0.setBreak }.compactMap(\.seconds)
        XCTAssertEqual(breakClock.first, 12, "the break starts on the whole break")
        XCTAssertEqual(breakClock.last, 5, "and hands over just above the lead-in")
        let handover = readings.lastIndex { $0.resting && $0.setBreak }! + 1
        XCTAssertTrue(readings[handover].leadIn)
        XCTAssertEqual(readings[handover].seconds, 4, "the lead-in carries the same countdown on")
        XCTAssertEqual(restTicks.filter(\.setBreak).map(\.seconds), Array((5...12).reversed()),
                       "no 3-2-1 before the lead-in's own")
    }

    func testARestBetweenRepsStillCountsToZero() {
        let (readings, restTicks) = run(shortPlan(), until: 24)
        let repRest = readings.filter { $0.resting && !$0.setBreak }.compactMap(\.seconds)
        XCTAssertEqual(repRest.first, 3)
        XCTAssertEqual(repRest.last, 1)
        XCTAssertEqual(restTicks.filter { !$0.setBreak }.map(\.seconds), [3, 2, 1])
    }

    func testWithNoLeadInTheBreakCountsToZero() {
        let (readings, restTicks) = run(shortPlan(setBreak: 6, leadIn: 0), until: 20)
        let breakClock = readings.filter { $0.resting && $0.setBreak }.compactMap(\.seconds)
        XCTAssertEqual(breakClock.first, 6)
        XCTAssertEqual(breakClock.last, 1)
        XCTAssertEqual(restTicks.filter(\.setBreak).map(\.seconds), [6, 5, 4, 3, 2, 1])
    }

    func testThePausedBreakAndTheSystemCountdownReadToTheNextSet() {
        var runner = SessionRunner(plan: shortPlan(), timerOnly: true)
        var t = 0.0
        runner.handle(.start, at: t)
        while !runner.isSetBreak {
            t += 0.25
            runner.handle(.tick, at: t)
        }
        XCTAssertEqual(runner.countdownRemainingInterval(at: t) ?? 0, 12, accuracy: 1e-9)
        runner.handle(.pause, at: t + 2)
        XCTAssertEqual(runner.secondsRemaining(at: t + 30), 10, "a paused break holds its reading")
        XCTAssertEqual(runner.countdownRemainingInterval(at: t + 30) ?? 0, 10, accuracy: 1e-9)
    }

    // MARK: - One countdown, one length

    /// Two sets of one pull per side, so the break comes early.
    private func onePullSets(setBreak: Int, leadIn: Int) -> SessionPlan {
        var p = plan(setBreak: setBreak, leadIn: leadIn, sets: 2)
        p.sets = [SetPlan(repsPerSide: 1), SetPlan(repsPerSide: 1)]
        return p
    }

    func testTheBreakAndItsLeadInKeepOneLength() {
        var session = SessionDriver(onePullSets(setBreak: 60, leadIn: 5), timerOnly: true)
        session.send(.start)
        session.wait(15)
        XCTAssertTrue(session.runner.isSetBreak)
        XCTAssertEqual(session.runner.countdownTotalSeconds, 60)
        XCTAssertEqual(session.runner.phaseRemainingFraction(at: session.now), 1)
        session.wait(54.75)
        XCTAssertEqual(session.runner.phase, .resting(slot: 0))
        XCTAssertEqual(session.runner.phaseRemainingFraction(at: session.now) ?? 0, 5.25 / 60, accuracy: 1e-9)
        session.wait(0.25)
        XCTAssertEqual(session.runner.phase, .leadIn(slot: 1))
        XCTAssertTrue(session.runner.isBreakLeadIn)
        XCTAssertEqual(session.runner.countdownTotalSeconds, 60, "the bar does not start again")
        XCTAssertEqual(session.runner.phaseRemainingFraction(at: session.now) ?? 0, 5.0 / 60, accuracy: 1e-9)
        session.wait(4)
        session.send(.pause)
        session.wait(9)
        XCTAssertTrue(session.runner.isBreakLeadIn, "also while paused")
        XCTAssertEqual(session.runner.countdownTotalSeconds, 60)
        XCTAssertEqual(session.runner.phaseRemainingFraction(at: session.now) ?? 0, 1.0 / 60, accuracy: 1e-9)
    }

    func testABreakShorterThanItsLeadInIsAsLongAsTheLeadIn() {
        var session = SessionDriver(onePullSets(setBreak: 3, leadIn: 5), timerOnly: true)
        session.send(.start)
        session.wait(15)
        XCTAssertEqual(session.runner.phase, .leadIn(slot: 1))
        XCTAssertTrue(session.runner.isBreakLeadIn)
        XCTAssertEqual(session.runner.countdownTotalSeconds, 5)
        XCTAssertEqual(session.runner.phaseRemainingFraction(at: session.now), 1)
    }

    /// The first lead-in, the one after Skip set and the one with no break to sit in.
    func testALeadInOfItsOwnStartsFull() {
        var session = SessionDriver(onePullSets(setBreak: 60, leadIn: 5), timerOnly: true)
        session.send(.start)
        for _ in 0..<2 {
            XCTAssertTrue(session.runner.phase.isCountingDown)
            XCTAssertFalse(session.runner.isBreakLeadIn)
            XCTAssertEqual(session.runner.countdownTotalSeconds, 5)
            XCTAssertEqual(session.runner.phaseRemainingFraction(at: session.now), 1)
            session.send(.skipSet)
        }

        var noBreak = SessionDriver(onePullSets(setBreak: 0, leadIn: 5), timerOnly: true)
        noBreak.send(.start)
        noBreak.wait(15)
        XCTAssertEqual(noBreak.runner.phase, .leadIn(slot: 1))
        XCTAssertFalse(noBreak.runner.isBreakLeadIn)
        XCTAssertEqual(noBreak.runner.countdownTotalSeconds, 5)
    }

    func testAnOrdinaryRestHasItsOwnLengthAndAPullHasNone() {
        var session = SessionDriver(plan(setBreak: 60, leadIn: 5, sets: 1), timerOnly: true)
        XCTAssertNil(session.runner.countdownTotalSeconds)
        session.send(.start)
        session.wait(5)
        XCTAssertNil(session.runner.countdownTotalSeconds, "pulling")
        session.wait(10)
        XCTAssertEqual(session.runner.countdownTotalSeconds, 20)
        session.wait(5)
        XCTAssertEqual(session.runner.phaseRemainingFraction(at: session.now), 0.75)
    }
}
