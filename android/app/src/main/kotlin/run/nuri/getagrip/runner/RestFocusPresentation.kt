// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.runner

import run.nuri.getagrip.engine.RunnerPhase

/** Presentation only: never changes the engine's rest deadline or release gate. */
internal object RestFocusPresentation {
    const val minimumScheduledSeconds = 10

    fun isResting(phase: RunnerPhase): Boolean = running(phase) is RunnerPhase.Resting

    /** Before the first pull, in any gap, and in any lead-in: no pull is due yet. */
    fun isBetweenPulls(phase: RunnerPhase): Boolean = when (running(phase)) {
        is RunnerPhase.Idle, is RunnerPhase.LeadIn, is RunnerPhase.Resting -> true
        else -> false
    }

    /** The phase a paused session is paused in. */
    tailrec fun running(phase: RunnerPhase): RunnerPhase =
        if (phase is RunnerPhase.Paused) running(phase.before) else phase
}
