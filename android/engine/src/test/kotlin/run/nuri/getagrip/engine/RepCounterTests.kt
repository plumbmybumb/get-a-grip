// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/// "REP 3/6" is counted the way "per side" is typed: a left and a right are one rep when the
/// hands alternate, and each hand counts its own when they do not. Translated from
/// Tests/RepCounterTests.swift.
class RepCounterTests {

    private fun plan(mode: HandMode, perSide: Int = 3, sets: Int = 1) = SessionPlan(
        sets = List(sets) { SetPlan(repsPerSide = perSide - it) },
        handMode = mode,
        holdSeconds = 2,
        restSeconds = 3,
        setBreakSeconds = 10,
        leadInSeconds = 1,
    )

    /// The rep at the start of every pull, without a gauge.
    private fun numbers(plan: SessionPlan): List<RepInSet?> {
        val session = SessionDriver(plan, timerOnly = true)
        session.send(RunnerEvent.Start)
        val out = mutableListOf<RepInSet?>()
        while (!session.runner.isFinished && session.now < 1_000) {
            session.wait(0.25)
            if (session.cues.last() == RunnerCue.RepStarted && session.runner.heldSeconds == 0.0) {
                out += session.runner.repInSet
            }
        }
        return out
    }

    private fun reps(vararg numbers: Int, of: Int = 3) = numbers.map { RepInSet(it, of) }

    @Test
    fun everyModeCountsPerSide() {
        assertEquals<List<RepInSet?>>(reps(1, 1, 2, 2, 3, 3), numbers(plan(HandMode.alternateEachRep)))
        assertEquals<List<RepInSet?>>(reps(1, 1, 2, 2, 3, 3), numbers(plan(HandMode.alternateRounds)))
        assertEquals<List<RepInSet?>>(reps(1, 2, 3, 1, 2, 3), numbers(plan(HandMode.alternateEachSet)))
        assertEquals<List<RepInSet?>>(reps(1, 2, 3), numbers(plan(HandMode.bothHands)))
        assertEquals<List<RepInSet?>>(
            reps(1, 1, 2, 2, 3, 3) + reps(1, 1, 2, 2, of = 2),
            numbers(plan(HandMode.alternateRounds, sets = 2)),
        )
    }

    @Test
    fun itLooksForwardInARestAndNotAtLetGo() {
        val session = SessionDriver(plan(HandMode.alternateRounds, sets = 2))
        assertEquals(RepInSet(1, 3), session.runner.repInSet, "connecting")
        assertEquals(1, session.runner.setNumber, "and the set beside it")
        session.send(RunnerEvent.Start)
        assertEquals(RepInSet(1, 3), session.runner.repInSet, "lead-in")
        session.wait(1.0)
        session.pull(); session.letGo()
        assertEquals(RepInSet(1, 3), session.runner.repInSet, "the switch: right is rep 1 too")
        session.wait(3.0)
        session.pull()
        assertEquals(RepInSet(1, 3), session.runner.repInSet, "at let go it has not moved on")
        session.letGo()
        assertEquals(RepInSet(2, 3), session.runner.repInSet, "the rest is before rep 2")
        session.send(RunnerEvent.Pause)
        assertEquals(RepInSet(2, 3), session.runner.repInSet)
        session.send(RunnerEvent.Resume)
        session.send(RunnerEvent.SkipSet)
        assertEquals(RepInSet(1, 2), session.runner.repInSet)
        session.send(RunnerEvent.Abort)
        assertNull(session.runner.repInSet, "nothing left to count")
        assertNull(session.runner.setNumber)
    }

    @Test
    fun anEmptyRoutineHasNoRep() {
        assertNull(SessionRunner(plan = SessionPlan(sets = emptyList())).repInSet)
        assertNull(SessionRunner(plan = SessionPlan(sets = emptyList())).setNumber)
    }
}
