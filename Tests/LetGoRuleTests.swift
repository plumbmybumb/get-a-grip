// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest
@testable import Doigt

/// When the session holds LET GO between two pulls, and what follows it.
///
/// Something counts down: the routine's own choice. Nothing does and the other hand is
/// next: always. Nothing does and the same hand is next: never. No gauge or no link: never.
final class LetGoRuleTests: XCTestCase {

    private func plan(perSide: Int = 2, sets: Int = 1, rest: Int = 0, setBreak: Int = 0, leadIn: Int = 0,
                      mode: HandMode = .alternateEachRep, waits: Bool = true,
                      band: ClosedRange<Double>? = nil, threshold: Double = 2) -> SessionPlan {
        SessionPlan(sets: (0..<sets).map { _ in
                        SetPlan(repsPerSide: perSide, targetLoKg: band?.lowerBound, targetHiKg: band?.upperBound)
                    },
                    handMode: mode, holdSeconds: 3, restSeconds: rest, setBreakSeconds: setBreak,
                    leadInSeconds: leadIn, thresholdKg: threshold, waitForReleaseBeforeRest: waits)
    }

    /// Started, first pull held to its end, and still on the edge.
    private func afterFirstPull(_ plan: SessionPlan, kg: Double = 20) -> SessionDriver {
        var session = SessionDriver(plan)
        session.send(.start)
        session.wait(Double(plan.leadInSeconds))
        session.pull(kg)
        return session
    }

    // MARK: - Nothing counts down

    /// The 0 s bug: the right hand's pull was armed, and started, on the left hand's load.
    func testNoRestBeforeTheOtherHandAlwaysWaitsForLetGo() {
        for mode in [HandMode.alternateEachRep, .alternateRounds] {
            for waits in [true, false] {
                var session = afterFirstPull(plan(mode: mode, waits: waits))
                XCTAssertEqual(session.runner.phase, .releasing(slot: 0), "\(mode) \(waits)")
                session.hold(20, for: 5)
                XCTAssertEqual(session.runner.phase, .releasing(slot: 0), "for as long as it takes")
                XCTAssertFalse(session.cues.contains(.armed(.right)))
                XCTAssertNil(session.runner.countdownTotalSeconds)
                session.letGo()
                XCTAssertEqual(session.runner.phase, .armed(slot: 1), "no countdown of 0 s in between")
                XCTAssertEqual(session.cues.last, .armed(.right))
            }
        }
    }

    func testNoRestBeforeTheSameHandIsOneContinuousHold() {
        XCTAssertEqual(afterFirstPull(plan(mode: .bothHands)).runner.phase, .armed(slot: 1))
        var session = afterFirstPull(plan(mode: .alternateEachSet))
        XCTAssertEqual(session.runner.phase, .armed(slot: 1), "left again")
        session.pull()
        XCTAssertEqual(session.runner.phase, .releasing(slot: 1), "but the right hand is next now")
        session.letGo()
        XCTAssertEqual(session.runner.phase, .armed(slot: 2))
    }

    func testWithNothingCountingDownTheLineIsTheLoadThatWouldStartTheNextPull() {
        // Release is 1.5 kg here, so a 1.2 kg hold used to arm the other hand and start it.
        var session = afterFirstPull(plan(band: 1.0...1.5), kg: 1.2)
        XCTAssertEqual(session.runner.phase, .releasing(slot: 0))
        session.sample(1.0)
        XCTAssertEqual(session.runner.phase, .releasing(slot: 0), "1.0 kg would still start it")
        session.sample(0.95)
        XCTAssertEqual(session.runner.phase, .armed(slot: 1))
    }

    func testAHeavyBandKeepsTheSessionsReleaseLine() {
        var session = afterFirstPull(plan(band: 15...25))
        session.sample(1.6)
        XCTAssertEqual(session.runner.phase, .releasing(slot: 0))
        session.sample(1.4)
        XCTAssertEqual(session.runner.phase, .armed(slot: 1))
    }

    func testAVeryLightBandNeverPutsTheLineBelowHalfAKilo() {
        var session = afterFirstPull(plan(band: 0.1...0.8), kg: 0.6)
        XCTAssertEqual(session.runner.phase, .releasing(slot: 0))
        session.sample(0.45)
        XCTAssertEqual(session.runner.phase, .armed(slot: 1))
    }

    /// A 0.5 kg threshold left a release line of zero, which a gauge at rest never falls
    /// below: waiting for it would hold LET GO forever.
    func testAThresholdOfHalfAKiloCanStillLetGo() {
        var session = afterFirstPull(plan(threshold: 0.5))
        XCTAssertEqual(session.runner.phase, .releasing(slot: 0))
        session.sample(0)
        XCTAssertEqual(session.runner.phase, .armed(slot: 1))
    }

    // MARK: - The release line

    /// Above zero and below the load that starts a pull, for every threshold a routine can
    /// hold; and from 1 kg up exactly the line it always was.
    func testTheReleaseLineSitsBetweenZeroAndTheThreshold() {
        var last = 0.0
        for tenths in 1...300 {
            let threshold = Double(tenths) / 10
            let line = SessionRunner.releaseLine(under: threshold)
            XCTAssertGreaterThanOrEqual(line, threshold / 2, "\(threshold)")
            XCTAssertLessThan(line, threshold)
            XCTAssertGreaterThan(line, last, "\(threshold): no jump down")
            XCTAssertLessThan(line - last, 0.101, "\(threshold): no jump up")
            if threshold >= 1 { XCTAssertEqual(line, threshold - min(2, max(0.5, threshold * 0.05)), "\(threshold)") }
            last = line
        }
    }

    func testComingOffALightThresholdStopsTheClockAndEndsLetGo() {
        for threshold in [0.5, 0.3, 0.1] {
            var session = SessionDriver(plan(rest: 20, threshold: threshold))
            session.send(.start)
            session.hold(threshold, for: 1)
            XCTAssertEqual(session.runner.phase, .working(slot: 0), "\(threshold)")
            session.hold(threshold * 0.6, for: 0.5)
            XCTAssertFalse(session.runner.isDropped, "\(threshold): lighter, still on the edge")
            let held = session.runner.heldSeconds
            session.hold(0, for: 1)
            XCTAssertTrue(session.runner.isDropped, "\(threshold)")
            XCTAssertEqual(session.runner.heldSeconds, held, accuracy: 0.05)
            session.pull(5)
            XCTAssertEqual(session.runner.phase, .releasing(slot: 0))
            session.sample(0)
            XCTAssertEqual(session.runner.phase, .resting(slot: 0), "\(threshold)")
        }
    }

    /// "Up to 10 kg" used to start on the gauge's own drift and never stop.
    func testABandFromZeroStillNeedsAPullAndStopsWithoutOne() {
        for gate in [TargetBandGate.outside, .below] {
            var plan = plan(rest: 20, band: 0...10)
            plan.targetBandGate = gate
            var session = SessionDriver(plan)
            session.send(.start)
            session.hold(0.2, for: 1)
            XCTAssertEqual(session.runner.phase, .armed(slot: 0))
            session.hold(5, for: 1)
            XCTAssertEqual(session.runner.phase, .working(slot: 0))
            session.sample(0.2)
            XCTAssertTrue(session.runner.isDropped)
        }
    }

    func testALightTargetLineStartsAndStops() {
        for line in [0.5, 0.75, 1] {
            var session = SessionDriver(plan(rest: 20, band: line...line))
            session.send(.start)
            session.hold(line, for: 1)
            XCTAssertEqual(session.runner.phase, .working(slot: 0), "\(line)")
            session.sample(0.2)
            XCTAssertTrue(session.runner.isDropped, "\(line)")
        }
    }

    func testOnlyALightHoldBeforeARestKeepsTheOldLine() {
        let session = afterFirstPull(plan(rest: 20, band: 1.0...1.5), kg: 1.2)
        XCTAssertEqual(session.runner.phase, .resting(slot: 0), "below the 1.5 kg release line, as before")
    }

    // MARK: - Something counts down

    func testARestWaitsForLetGoOnlyWhenTheRoutineAsks() {
        XCTAssertEqual(afterFirstPull(plan(rest: 20)).runner.phase, .releasing(slot: 0))
        var session = afterFirstPull(plan(rest: 20, waits: false))
        XCTAssertEqual(session.runner.phase, .resting(slot: 0), "still gripping, and the rest runs")
        XCTAssertEqual(session.runner.secondsRemaining(at: session.now), 20)
        session.hold(20, for: 1)
        XCTAssertEqual(session.runner.secondsRemaining(at: session.now), 19)
    }

    func testABreakTheLeadInSwallowsStillWaitsAndThenCountsIn() {
        for waits in [true, false] {
            var session = afterFirstPull(plan(perSide: 1, sets: 2, setBreak: 3, leadIn: 5, waits: waits))
            session.letGo()
            session.pull()
            if waits {
                XCTAssertEqual(session.runner.phase, .releasing(slot: 1))
                session.letGo()
            }
            XCTAssertEqual(session.runner.phase, .leadIn(slot: 2), "straight to the lead-in, no 0 s break")
            XCTAssertEqual(session.runner.secondsRemaining(at: session.now), 5)
            XCTAssertTrue(session.runner.isBreakLeadIn)
            session.wait(5)
            XCTAssertEqual(session.runner.phase, .armed(slot: 2))
        }
    }

    // MARK: - No gauge, no link

    func testWithoutAGaugeThereIsNoLetGoAndNoZeroCountdown() {
        for mode in HandMode.allCases {
            var session = SessionDriver(plan(sets: 2, mode: mode), timerOnly: true)
            session.send(.start)
            session.wait(Double(3 * session.runner.slots.count))
            XCTAssertTrue(session.runner.isFinished, "\(mode): hold after hold, nothing to wait for")
            XCTAssertFalse(session.cues.contains(.restTick(secondsRemaining: 0)))
            XCTAssertFalse(session.cues.contains(.leadInTick(secondsRemaining: 0)))
        }
    }

    func testADeadLinkNeverHoldsLetGo() {
        var session = SessionDriver(plan())
        session.send(.start)
        session.hold(20, for: 1)
        session.send(.connectionLost)
        session.send(.skipRep)
        XCTAssertEqual(session.runner.phase, .armed(slot: 1))
    }

    private struct Gap { let name: String; let plan: SessionPlan; let after: RunnerPhase; let seconds: Int? }

    private var gaps: [Gap] {
        [Gap(name: "0 s to the other hand", plan: plan(), after: .armed(slot: 1), seconds: nil),
         Gap(name: "a rest", plan: plan(rest: 20), after: .resting(slot: 0), seconds: 20),
         Gap(name: "a swallowed break", plan: plan(perSide: 1, sets: 2, setBreak: 3, leadIn: 5, mode: .bothHands),
             after: .leadIn(slot: 1), seconds: 5)]
    }

    func testLosingTheLinkAtLetGoMovesOn() {
        for gap in gaps {
            var session = afterFirstPull(gap.plan)
            XCTAssertEqual(session.runner.phase, .releasing(slot: 0), gap.name)
            XCTAssertEqual(session.send(.connectionLost).first, .connectionLost)
            XCTAssertEqual(session.runner.phase, gap.after, gap.name)
            XCTAssertEqual(session.runner.secondsRemaining(at: session.now), gap.seconds, gap.name)
        }
    }

    func testLosingTheLinkWhileLetGoIsPausedMovesOnBehindThePause() {
        for gap in gaps {
            var session = afterFirstPull(gap.plan)
            session.send(.pause)
            session.wait(4)
            session.send(.connectionLost)
            XCTAssertEqual(session.runner.phase, .paused(before: gap.after), gap.name)
            session.wait(4)
            XCTAssertEqual(session.runner.secondsRemaining(at: session.now), gap.seconds, "\(gap.name): paused")
            session.send(.resume)
            XCTAssertEqual(session.runner.phase, gap.after, gap.name)
            XCTAssertEqual(session.runner.secondsRemaining(at: session.now), gap.seconds, "\(gap.name): whole")
            guard let seconds = gap.seconds else { continue }
            session.wait(Double(seconds))
            XCTAssertEqual(session.runner.phase, .armed(slot: 1), gap.name)
        }
    }

    // MARK: - The link is back and the edge is still loaded

    /// Nobody saw the left hand let go, so its load is not the right hand's pull.
    func testAReconnectAtLetGoAsksForItAgain() {
        for mode in [HandMode.alternateEachRep, .alternateRounds] {
            var session = afterFirstPull(plan(mode: mode))
            session.send(.connectionLost)
            session.wait(4)
            session.send(.connectionRestored)
            XCTAssertEqual(session.runner.phase, .armed(slot: 1), "nothing read yet")
            session.hold(20, for: 2)
            XCTAssertEqual(session.runner.phase, .releasing(slot: 0), "\(mode)")
            session.letGo()
            XCTAssertEqual(session.runner.phase, .armed(slot: 1))
            XCTAssertEqual(session.cues.last, .armed(.right))
            session.hold(20, for: 1)
            XCTAssertEqual(session.runner.phase, .working(slot: 1))
        }
    }

    func testLettingGoWhileTheLinkWasDownNeedsNothingMore() {
        var session = afterFirstPull(plan())
        session.send(.connectionLost)
        session.send(.connectionRestored)
        session.letGo()
        XCTAssertEqual(session.runner.phase, .armed(slot: 1))
        session.hold(20, for: 1)
        XCTAssertEqual(session.runner.phase, .working(slot: 1))
    }

    func testAReconnectBehindAPauseAsksForItToo() {
        // The link comes back before Resume, with a reading or without one; or only after Resume.
        for (resumesFirst, reads) in [(false, true), (false, false), (true, true)] {
            var session = afterFirstPull(plan())
            session.send(.pause)
            session.send(.connectionLost)
            if resumesFirst { session.send(.resume) }
            session.send(.connectionRestored)
            if reads { session.sample(20) }
            if !resumesFirst { session.send(.resume) }
            session.hold(20, for: 1)
            XCTAssertEqual(session.runner.phase, .releasing(slot: 0), "resumes first: \(resumesFirst), reads: \(reads)")
            session.letGo()
            XCTAssertEqual(session.runner.phase, .armed(slot: 1))
        }
    }

    func testAPullSkippedWithoutALinkAsksForItToo() {
        var session = SessionDriver(plan())
        session.send(.start)
        session.hold(20, for: 1)
        session.send(.connectionLost)
        session.send(.skipRep)
        session.send(.connectionRestored)
        session.hold(20, for: 1)
        XCTAssertEqual(session.runner.phase, .releasing(slot: 0), "the left hand never let go")
    }

    /// The right hand's pull was only ever armed on paper, so skipping it leaves the left hand
    /// on the edge, and its own next pull goes on from there.
    func testSkippingPastTheOtherHandsPullIsOneContinuousHold() {
        // Skipped without a link; or behind a pause, with the load read before Resume.
        for paused in [false, true] {
            var session = afterFirstPull(plan())
            if paused { session.send(.pause) }
            session.send(.connectionLost)
            if paused {
                session.send(.connectionRestored)
                session.sample(20)
                session.send(.resume)
            }
            session.send(.skipRep)
            XCTAssertEqual(session.runner.phase, .armed(slot: 2), "paused: \(paused)")
            session.send(.connectionRestored)
            session.hold(20, for: 1)
            XCTAssertEqual(session.runner.phase, .working(slot: 2), "paused: \(paused)")
        }
    }

    func testAReconnectAsksNothingOfTheSameHandOrAfterACountdown() {
        var same = SessionDriver(plan(mode: .bothHands))
        same.send(.start)
        same.hold(20, for: 1)
        same.send(.connectionLost)
        same.send(.skipRep)
        same.send(.connectionRestored)
        same.hold(20, for: 1)
        XCTAssertEqual(same.runner.phase, .working(slot: 1), "one continuous hold")

        var rested = afterFirstPull(plan(rest: 5))
        rested.send(.connectionLost)
        rested.send(.connectionRestored)
        rested.wait(5)
        rested.hold(20, for: 1)
        XCTAssertEqual(rested.runner.phase, .working(slot: 1), "five seconds to let go, as before")
    }

    // MARK: - Skip set

    func testSkipSetWithTheOtherHandLoadedWaitsAndThenArms() {
        for waits in [true, false] {
            var session = afterFirstPull(plan(sets: 2, rest: 20, setBreak: 60, waits: waits))
            session.letGo(); session.wait(20)
            session.hold(20, for: 1)
            XCTAssertEqual(session.runner.phase, .working(slot: 1), "the right hand is on it")
            session.send(.skipSet)
            XCTAssertEqual(session.runner.phase, .releasing(slot: 3), "the next set starts with the left")
            session.hold(20, for: 1)
            XCTAssertFalse(session.runner.isBreakLeadIn)
            session.letGo()
            XCTAssertEqual(session.runner.phase, .armed(slot: 4), "no break is owed")
        }
    }

    func testSkipSetWithTheNextSetsHandLoadedArmsAtOnce() {
        var session = SessionDriver(plan(sets: 2, rest: 20, setBreak: 60))
        session.send(.start)
        session.hold(20, for: 1)
        session.send(.skipSet)
        XCTAssertEqual(session.runner.phase, .armed(slot: 4))
    }

    func testSkipSetGoesStraightToALeadInWhateverIsLoaded() {
        for waits in [true, false] {
            var session = afterFirstPull(plan(sets: 2, rest: 20, setBreak: 60, leadIn: 5, waits: waits))
            session.letGo(); session.wait(20)
            session.hold(20, for: 1)
            session.send(.skipSet)
            XCTAssertEqual(session.runner.phase, .leadIn(slot: 4))
            XCTAssertEqual(session.runner.countdownTotalSeconds, 5, "its own countdown")
        }
    }

    func testSkipSetFromLetGoOwesNothingEither() {
        // The left hand is at LET GO before a rest; skipping the set makes it the next hand.
        var session = afterFirstPull(plan(sets: 2, rest: 20, setBreak: 60))
        XCTAssertEqual(session.runner.phase, .releasing(slot: 0))
        session.send(.skipSet)
        XCTAssertEqual(session.runner.phase, .armed(slot: 4))
    }

    /// The set after a skipped one pays its rests and its break as usual.
    func testTheRestsComeBackAfterSkipSet() {
        var session = SessionDriver(plan(perSide: 1, sets: 3, rest: 20, setBreak: 60))
        session.send(.start)
        session.send(.skipSet)
        XCTAssertEqual(session.runner.phase, .armed(slot: 2))
        session.pull(); session.letGo()
        XCTAssertEqual(session.runner.phase, .resting(slot: 2))
        XCTAssertEqual(session.runner.countdownTotalSeconds, 20)
    }

    // MARK: - The hand on the edge

    /// The skipped right-hand pull was never armed, so the left hand is still the one on the
    /// edge and its next pull is the same hand: one continuous hold.
    func testAPullSkippedAtLetGoDoesNotChangeTheHandOnTheEdge() {
        var session = afterFirstPull(plan())
        session.send(.skipRep)
        XCTAssertEqual(session.runner.phase, .armed(slot: 2))
    }

    func testAPullSkippedFromARestDoesNotChangeTheHandOnTheEdge() {
        var session = afterFirstPull(plan(perSide: 1, sets: 2, rest: 20, waits: false))
        XCTAssertEqual(session.runner.phase, .resting(slot: 0))
        session.sample(20)
        session.send(.skipRep)
        XCTAssertEqual(session.runner.phase, .armed(slot: 2), "left again, still gripping")
    }

    func testAPullSkippedWhileArmedDoesChangeIt() {
        var session = SessionDriver(plan(band: 15...25))
        session.send(.start)
        session.hold(8, for: 1)
        XCTAssertEqual(session.runner.phase, .armed(slot: 0), "loaded, but under the band")
        session.send(.skipRep)
        XCTAssertEqual(session.runner.phase, .releasing(slot: 0))
        session.letGo()
        XCTAssertEqual(session.runner.phase, .armed(slot: 1))
    }

    func testAPauseAtLetGoComesBackToLetGo() {
        var session = afterFirstPull(plan())
        session.send(.pause)
        session.letGo()
        session.send(.resume)
        XCTAssertEqual(session.runner.phase, .releasing(slot: 0))
        session.letGo()
        XCTAssertEqual(session.runner.phase, .armed(slot: 1))
    }
}
