// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest
@testable import Doigt

/// The timing rules hold whatever order things happen in: random routines, each driven through
/// random pulls, waits, skips, pauses and link drops. The seed is fixed, so a failure repeats,
/// and the Kotlin engine runs the same sessions.
final class RunnerAnyOrderTests: XCTestCase {

    /// SplitMix64, in both languages.
    private struct Dice {
        var state: UInt64
        mutating func roll(_ sides: Int) -> Int {
            state &+= 0x9E37_79B9_7F4A_7C15
            var z = state
            z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
            z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
            return Int((z ^ (z >> 31)) % UInt64(sides))
        }
        mutating func pick<T>(_ options: [T]) -> T { options[roll(options.count)] }
    }

    private func randomPlan(_ dice: inout Dice) -> SessionPlan {
        let mode = dice.pick([HandMode.alternateRounds, .alternateRounds, .alternateEachRep, .alternateEachSet, .bothHands])
        let sets = (0..<1 + dice.roll(3)).map { _ -> SetPlan in
            let band = dice.pick([nil, nil, 1.0...1.5, 15.0...25.0])
            return SetPlan(repsPerSide: 1 + dice.roll(3), targetLoKg: band?.lowerBound, targetHiKg: band?.upperBound)
        }
        return SessionPlan(sets: sets, handMode: mode, startingHand: dice.pick([.left, .right]),
                           holdSeconds: 1 + dice.roll(3), restSeconds: dice.pick([0, 0, 3, 5, 8]),
                           setBreakSeconds: dice.pick([0, 3, 6, 9]), leadInSeconds: dice.pick([0, 0, 3, 5]),
                           thresholdKg: dice.pick([2, 2, 1, 0.5]), waitForReleaseBeforeRest: dice.roll(2) == 0)
    }

    /// Whose load is on the edge, from the readings alone. A pull never starts on the other
    /// hand's, not even one from before the link went.
    private struct Edge {
        private(set) var holder: Side?
        /// The last reading came over a live link. One that did not says nothing about now.
        private(set) var isKnown = true

        mutating func follow(_ event: RunnerEvent, from was: SessionRunner, to now: SessionRunner, started: Bool,
                             linkUp: Bool, _ name: String) {
            switch event {
            case .sample(let sample):
                isKnown = linkUp
                guard was.results.count < was.slots.count else { return }
                let next = was.slots[was.results.count]
                let line = min(SessionRunner.releaseLine(under: was.plan.thresholdKg),
                               max(0.5, next.targetBand?.lowerBound ?? was.plan.thresholdKg))
                if sample.kg < line { holder = nil }
                if started, let holder { XCTAssertEqual(holder, next.side, "\(name): started on the \(holder) hand") }
                switch was.phase {
                case .armed, .working: if sample.kg >= line, holder == nil { holder = next.side }
                default: break
                }
            default: break
            }
            // A typed rest outlasts the release. What a hand's own rest has left may not.
            if now.countdownTotalSeconds != nil, now.plan.handMode != .alternateRounds { holder = nil }
        }
    }

    func testTheRulesHoldInAnyOrderOfEvents() {
        for seed in 0..<300 {
            var dice = Dice(state: UInt64(seed))
            let plan = randomPlan(&dice)
            let timerOnly = dice.roll(5) == 0
            var session = SessionDriver(plan, timerOnly: timerOnly)
            var linkUp = !timerOnly
            var edge = Edge()
            var waived = false

            func step(_ move: Int, _ session: inout SessionDriver) {
                switch move {
                case 0..<6: session.sample(dice.pick([0, 0.2, 1.2, 1.7, 3, 20, 20, 20]))
                case 6..<10: session.wait(0.25)
                case 10: session.send(.skipRep)
                case 11: session.send(dice.roll(3) == 0 ? .skipSet : .tick)
                case 12: session.send(.pause)
                case 13, 14: session.send(.resume)
                case 15: session.send(.connectionLost); linkUp = false
                default: session.send(.connectionRestored); linkUp = !timerOnly
                }
            }

            session.send(.start)
            for _ in 0..<60 where !session.runner.isFinished {
                let move = dice.roll(17)
                // Long enough in one place for a hold or a rest to end.
                for _ in 0..<(move < 10 ? 1 + dice.roll(60) : 1) where !session.runner.isFinished {
                    let before = session
                    step(move, &session)
                    if session.runner.results.count > before.runner.results.count { waived = false }
                    if case .skipSet = session.last, before.runner.results.count < session.runner.results.count { waived = true }
                    check(session, after: before, skipped: move == 10 || move == 11, linkUp: linkUp,
                          edge: edge, waived: waived, "seed \(seed)")
                    if !timerOnly {
                        edge.follow(session.last, from: before.runner, to: session.runner,
                                    started: session.cues.dropFirst(before.cues.count).contains(.repStarted),
                                    linkUp: linkUp, "seed \(seed)")
                    }
                }
            }

            // And it can always be finished, by pulling when asked and letting go when asked.
            session.send(.resume)
            session.send(.connectionRestored)
            for _ in 0..<20_000 where !session.runner.isFinished {
                switch session.runner.phase {
                case .armed, .working where !timerOnly:
                    session.sample(session.runner.currentSlot?.targetBand.map { ($0.lowerBound + $0.upperBound) / 2 } ?? 20)
                case .releasing: session.sample(0)
                default: session.wait(0.25)
                }
            }
            XCTAssertTrue(session.runner.isFinished, "seed \(seed) is stuck in \(session.runner.phase)")
            XCTAssertEqual(session.runner.results.count, session.runner.slots.count, "seed \(seed)")
        }
    }

    private func check(_ session: SessionDriver, after before: SessionDriver, skipped: Bool, linkUp: Bool,
                       edge: Edge, waived: Bool, _ name: String) {
        let now = session.runner, was = before.runner
        let new = session.cues.dropFirst(before.cues.count)

        XCTAssertFalse(new.contains(.restTick(secondsRemaining: 0)) || new.contains(.leadInTick(secondsRemaining: 0)),
                       "\(name): a countdown of 0 s")
        if case .releasing = now.phase { XCTAssertTrue(linkUp, "\(name): LET GO that nothing can observe") }

        // A pull handed straight over to the other hand never finds this one still loaded. (Skip
        // set may come back round to the hand on the edge, which is one continuous hold.)
        if let slot = now.currentSlot, let last = was.currentSlot, last.side != slot.side, linkUp,
           edge.isKnown, let holder = edge.holder, holder != slot.side,
           was.countdownTotalSeconds == nil, new.contains(.armed(slot.side)) {
            XCTAssertLessThan(now.currentKg, max(0.5, slot.targetBand?.lowerBound ?? now.plan.thresholdKg),
                              "\(name): \(slot.side) armed on the other hand's load")
        }

        // One countdown keeps one length, from a set break into its lead-in, and only runs down.
        if !skipped, was.isSetBreak || was.isBreakLeadIn, let total = now.countdownTotalSeconds {
            XCTAssertEqual(total, was.countdownTotalSeconds, name)
            XCTAssertLessThanOrEqual(now.phaseRemainingFraction(at: session.now) ?? 2,
                                     (was.phaseRemainingFraction(at: before.now) ?? 0) + 1e-9, name)
        }

        guard now.plan.handMode == .alternateRounds else { return }
        // Nobody is asked to pull with more than half a second of their own rest to go, except
        // after Skip set, which owes no rest.
        if !waived, let slot = now.currentSlot, new.contains(.armed(slot.side)) || new.contains(.repStarted) {
            let rest = Double(PlanMath.rest(now.plan.sets[slot.setIndex], in: now.plan))
            XCTAssertGreaterThan(before.recovery(slot.side), 1 - 0.76 / max(rest, 0.76) - 1e-9,
                                 "\(name): \(slot.side) asked to pull too soon")
        }
        for side in [Side.left, .right] {
            let level = session.recovery(side), previous = before.recovery(side)
            XCTAssertTrue((0...1).contains(level), "\(name): \(side) at \(level)")
            if skipped || now.isFinished { continue }
            // A hand empties only by letting go of a pull or a LET GO of its own.
            if previous < 1 || was.phase == now.phase {
                XCTAssertGreaterThanOrEqual(level, previous - 1e-9, "\(name): \(side) fell in \(now.phase)")
            }
            if was.phase == now.phase, now.phase.isPaused {
                XCTAssertEqual(level, previous, accuracy: 1e-9, "\(name): \(side) moved while paused")
            }
        }
    }
}
