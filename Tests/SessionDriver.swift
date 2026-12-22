// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation
@testable import Doigt

/// A `SessionRunner` with a hand on it: samples whose device clock moves with the wall
/// clock, ticks at 4 Hz, and every cue kept. Every step is a binary fraction of a second, so
/// a wait of 20 s ends a 20 s rest exactly.
struct SessionDriver {
    private(set) var runner: SessionRunner
    private(set) var now: TimeInterval = 0
    private(set) var cues: [RunnerCue] = []
    private(set) var last = RunnerEvent.start
    private var micros: UInt32 = 0

    init(_ plan: SessionPlan, timerOnly: Bool = false) {
        runner = SessionRunner(plan: plan, timerOnly: timerOnly)
    }

    @discardableResult
    mutating func send(_ event: RunnerEvent) -> [RunnerCue] {
        let emitted = runner.handle(event, at: now)
        last = event
        cues += emitted
        return emitted
    }

    /// One reading, a thirty-second of a second later.
    @discardableResult
    mutating func sample(_ kg: Double) -> [RunnerCue] {
        now += 0.03125
        micros &+= 31_250
        return send(.sample(ForceSample(kg: kg, deviceMicros: micros)))
    }

    mutating func hold(_ kg: Double, for seconds: Double) {
        for _ in 0..<Int((seconds / 0.03125).rounded()) { sample(kg) }
    }

    /// Hold until the pull is recorded, and stay on the edge.
    mutating func pull(_ kg: Double = 20) {
        let recorded = runner.results.count
        for _ in 0..<10_000 where runner.results.count == recorded { sample(kg) }
    }

    /// Come off the edge.
    mutating func letGo() { sample(0.2) }

    /// Wall clock only, in quarter seconds.
    mutating func wait(_ seconds: Double) {
        for _ in 0..<Int((seconds / 0.25).rounded()) {
            now += 0.25
            send(.tick)
        }
    }

    func recovery(_ side: Side) -> Double { runner.handRecovery(side, at: now) ?? -1 }
}
