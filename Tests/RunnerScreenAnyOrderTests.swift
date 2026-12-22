// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest
@testable import Doigt

/// What the runner screen and the lock screen card are told, whatever order things happen in:
/// random routines driven through random pulls, waits, skips, pauses and link drops, each
/// publish held against the engine's own phase. The seed is fixed, so a failure repeats.
@MainActor
final class RunnerScreenAnyOrderTests: XCTestCase {
    /// SplitMix64: the system generator cannot repeat a failure.
    private struct Seeded: RandomNumberGenerator {
        var state: UInt64
        mutating func next() -> UInt64 {
            state &+= 0x9E37_79B9_7F4A_7C15
            var z = state
            z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
            z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
            return z ^ (z >> 31)
        }
        mutating func below(_ bound: Int) -> Int { Int.random(in: 0..<bound, using: &self) }
        mutating func pick<T>(_ values: [T]) -> T { values[below(values.count)] }
    }

    private func plan(_ random: inout Seeded) -> SessionPlan {
        var plan = SessionPlan()
        plan.handMode = random.pick([.alternateRounds, .alternateRounds, .alternateEachRep,
                                     .alternateEachSet, .bothHands])
        plan.startingHand = random.pick([.left, .right])
        plan.holdSeconds = 1 + random.below(3)
        plan.restSeconds = random.pick([0, 3, 5, 8, 12])
        plan.setBreakSeconds = random.pick([0, 3, 6, 12])
        plan.leadInSeconds = random.pick([0, 0, 3, 5])
        plan.waitForReleaseBeforeRest = random.below(2) == 0
        plan.sets = (0...random.below(3)).map { _ in
            var set = SetPlan(grip: random.pick([GripSpec(),
                                                 GripSpec(edgeMM: 15, fingers: .frontTwo),
                                                 GripSpec(fingers: .frontTwo, position: .pinch)]),
                              repsPerSide: 1 + random.below(3))
            if random.below(2) == 0 { (set.targetLoKg, set.targetHiKg) = (8, 12) }
            return set
        }
        return plan
    }

    /// Every moment met in a routine with a rest per hand: proof that the walks go everywhere.
    private var met: Set<String> = []

    func testTheScreenAndTheCardFollowTheEngineInAnyOrderOfEvents() async {
        for seed in 0..<200 {
            var random = Seeded(state: UInt64(seed))
            var draft = RoutineDraft.blank(named: "Any order")
            draft.plan = plan(&random)
            let timerOnly = random.below(4) == 0
            let client = RecordingProgressorClient()
            client.setState(.connected)
            let card = RunnerActivityRecorder()
            card.isRunning = true
            let session = RunnerSession(template: SessionTemplate(draft: draft, sortIndex: 0),
                                        device: DeviceStore(client: client), timerOnly: timerOnly,
                                        liveActivity: card, cues: RunnerCueRecorder(),
                                        draftStore: nil, activityStartDelay: nil)
            let watch = Watch(session: session, card: card, plan: session.runner.plan,
                              name: "seed \(seed), timerOnly \(timerOnly)")
            // Connecting, before anything has started.
            session.send(.tick)
            watch.check()
            session.send(.start)
            watch.check()

            var micros: UInt32 = 0
            var turns = 0
            while !session.isFinished, turns < 90 {
                turns += 1
                let move = random.below(18)
                let load = random.pick([0, 0.2, 1.7, 5, 10, 10, 10, 20])
                for _ in 0..<(move < 11 ? 1 + random.below(60) : 1) where !session.isFinished {
                    switch move {
                    case ..<11:
                        micros &+= 100_000
                        if !timerOnly, move < 9, !session.runner.linkIsDown {
                            session.send(.sample(ForceSample(kg: load, deviceMicros: micros)))
                            watch.check()
                        }
                        session.debugAdvanceClock(by: 0.1)
                    case 11: session.send(.skipRep)
                    case 12: if random.below(3) == 0 { session.send(.skipSet) }
                    case 13: session.send(.pause)
                    case 14, 15: session.send(.resume)
                    case 16: if !timerOnly { session.send(.connectionLost) }
                    default: if !timerOnly { session.send(.connectionRestored) }
                    }
                    watch.check(skipped: move == 11 || move == 12)
                }
                await session.lastActivityPush?.value
                watch.checkCard()
            }
            met.formUnion(watch.met)
        }
        XCTAssertEqual(met, ["ready", "break's ready", "armed", "working", "slipped", "too heavy", "let go",
                             "switch", "rest", "set break", "paused"])
    }

    /// Holds one publish against the engine, and against the publish before it.
    @MainActor
    private final class Watch {
        let session: RunnerSession
        let card: RunnerActivityRecorder
        let plan: SessionPlan
        let name: String
        var met: Set<String> = []
        private var countdown: (slot: Int?, left: Double)?
        private var fills: [Side: Double] = [.left: 1, .right: 1]

        init(session: RunnerSession, card: RunnerActivityRecorder, plan: SessionPlan, name: String) {
            self.session = session
            self.card = card
            self.plan = plan
            self.name = name
        }

        private var rounds: Bool { plan.handMode == .alternateRounds }

        private var running: RunnerPhase {
            if case .paused(let inner) = session.runner.phase { return inner }
            return session.runner.phase
        }

        /// Read only by a check that fails: assertion messages are not built otherwise.
        private var at: String {
            "\(name): \(session.runner.phase) after \(session.runner.results.map(\.outcome.rawValue)) of \(plan)"
        }

        /// The pull the screen is about: the next one while resting.
        private var slot: RepSlot {
            let runner = session.runner
            return switch running {
            case .resting(let index): runner.slots[index + 1]
            default: runner.slots[running.slotIndex ?? 0]
            }
        }

        private var isSwitching: Bool {
            guard rounds, session.timerOnly, case .resting(let index) = running else { return false }
            let slot = session.runner.slots[index]
            let swap = min(5, PlanMath.rest(plan.sets[slot.setIndex], in: plan))
            return !slot.isLastOfSet && (session.runner.countdownTotalSeconds ?? 0) <= swap
        }

        private var rep: (number: Int, count: Int) {
            let count = plan.sets[slot.setIndex].repsPerSide
            let alternates = plan.handMode == .alternateRounds || plan.handMode == .alternateEachRep
            return ((alternates ? slot.repIndex / 2 : slot.repIndex % count) + 1, count)
        }

        func check(skipped: Bool = false) {
            let runner = session.runner
            let shown = session.snapshot
            guard !runner.isFinished else { return }
            let running = running, slot = slot, switching = isSwitching

            // One countdown, one identity: it only runs down. A new one starts full.
            if running.isCountingDown, let left = session.phaseRemainingFraction {
                if let last = countdown, last.slot == shown.countdownID {
                    XCTAssertLessThanOrEqual(left, last.left + 1e-9, "Refilled. \(at)")
                } else {
                    XCTAssertGreaterThan(left, 0.6, "A new countdown began part-way. \(at)")
                }
                countdown = (shown.countdownID, left)
            } else {
                countdown = nil
            }

            XCTAssertEqual(shown.repInSet?.number, rep.number, at)
            XCTAssertEqual(shown.repInSet?.count, rep.count, at)
            XCTAssertEqual(shown.setNumber, slot.setIndex + 1, at)

            // The layout, and every other hands mode exactly as it was.
            let between = switch running { case .idle, .leadIn, .resting: true; default: false }
            XCTAssertEqual(shown.showsTwoHands, rounds, at)
            XCTAssertEqual(shown.isHandSwitch, switching, at)
            if rounds {
                XCTAssertEqual(shown.showsRestFocus, between, at)
                XCTAssertEqual(shown.highlightedHand,
                               between ? (switching ? slot.side : nil) : (runner.handOnEdge ?? slot.side), at)
            } else {
                var long = false
                if case .resting = running { long = (runner.countdownTotalSeconds ?? 0) >= 10 }
                XCTAssertEqual(shown.showsRestFocus, long, at)
                XCTAssertNil(shown.leftGrip, at)
                XCTAssertNil(shown.rightGrip, at)
            }

            // Each hand draws what it holds or its next pull, and a fill only drops when a
            // hand lets go.
            for side in [Side.left, .right] {
                let fill = side == .left ? session.leftRecovery : session.rightRecovery
                let before = fills[side] ?? 1
                fills[side] = fill
                XCTAssertTrue((0...1).contains(fill), at)
                guard rounds else { XCTAssertEqual(fill, 1, at); continue }
                if runner.handOnEdge == side {
                    XCTAssertEqual(fill, 1, at)
                } else if let next = runner.slots.dropFirst(runner.results.count).first(where: { $0.side == side }) {
                    XCTAssertEqual(side == .left ? shown.leftGrip : shown.rightGrip, next.grip, at)
                }
                if !skipped, before < 1 { XCTAssertGreaterThanOrEqual(fill, before - 1e-9, "\(side) fell. \(at)") }
                // The hand asked to pull is ready, unless a skip cut its rest short.
                if case .armed = running, slot.side == side,
                   !runner.results.contains(where: { $0.outcome == .skipped }) {
                    XCTAssertEqual(fill, 1, accuracy: 0.02, "\(side) asked to pull. \(at)")
                }
            }
            if rounds { met.insert(moment(switching: switching)) }
        }

        private func moment(switching: Bool) -> String {
            let runner = session.runner
            if runner.phase.isPaused { return "paused" }
            return switch running {
            case .idle: "ready"
            case .leadIn: runner.isBreakLeadIn ? "break's ready" : "ready"
            case .armed: "armed"
            case .working: runner.isDropped ? "slipped" : runner.isOverTarget ? "too heavy" : "working"
            case .releasing: "let go"
            default: switching ? "switch" : runner.isSetBreak ? "set break" : "rest"
            }
        }

        /// The last card pushed says what the screen says, so nothing that changed was filtered out.
        func checkCard() {
            let runner = session.runner
            guard !runner.isFinished, let shown = card.states.last else { return }
            let phase: SessionActivity.Phase = switch runner.phase {
            case .paused: .paused
            case .leadIn, .idle: .leadIn
            case .armed: .armed
            case .working: .pulling
            case .releasing: .releasing
            default: isSwitching ? .switching : .resting
            }
            XCTAssertEqual(shown.phase, phase, at)
            XCTAssertEqual(shown.side, slot.side, at)
            XCTAssertEqual(shown.grip, slot.grip, at)
            XCTAssertEqual(shown.setNumber, slot.setIndex + 1, at)
            XCTAssertEqual(shown.repPosition, rep.number, at)
            XCTAssertEqual(shown.repTotal, rep.count, at)
        }
    }
}
