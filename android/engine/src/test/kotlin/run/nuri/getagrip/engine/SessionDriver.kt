// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.engine

import kotlin.math.roundToInt

/// A `SessionRunner` with a hand on it: samples whose device clock moves with the wall
/// clock, ticks at 4 Hz, and every cue kept. Every step is a binary fraction of a second, so
/// a wait of 20 s ends a 20 s rest exactly. Translated from Tests/SessionDriver.swift.
class SessionDriver(plan: SessionPlan, timerOnly: Boolean = false) {
    val runner = SessionRunner(plan = plan, timerOnly = timerOnly)
    var now = 0.0
        private set
    val cues = mutableListOf<RunnerCue>()
    var last: RunnerEvent = RunnerEvent.Start
        private set
    private var micros = 0u

    fun send(event: RunnerEvent): List<RunnerCue> {
        val emitted = runner.handle(event, at = now)
        last = event
        cues += emitted
        return emitted
    }

    /// One reading, a thirty-second of a second later.
    fun sample(kg: Double): List<RunnerCue> {
        now += 0.03125
        micros += 31_250u
        return send(RunnerEvent.Sample(ForceSample(kg, micros)))
    }

    fun hold(kg: Double, seconds: Double) = repeat((seconds / 0.03125).roundToInt()) { sample(kg) }

    /// Hold until the pull is recorded, and stay on the edge.
    fun pull(kg: Double = 20.0) {
        val recorded = runner.results.size
        var left = 10_000
        while (runner.results.size == recorded && left-- > 0) sample(kg)
    }

    /// Come off the edge.
    fun letGo() {
        sample(0.2)
    }

    /// Wall clock only, in quarter seconds.
    fun wait(seconds: Double) = repeat((seconds / 0.25).roundToInt()) {
        now += 0.25
        send(RunnerEvent.Tick)
    }

    fun recovery(side: Side): Double = runner.handRecovery(side, at = now) ?: -1.0
}
