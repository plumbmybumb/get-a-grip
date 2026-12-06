// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 s0nia.

package run.nuri.getagrip.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/// The next set's lead-in counts down inside the break between sets, and the break's
/// clock counts down to the next set so the lead-in carries it on. Translated from
/// Tests/LeadInBreakTests.swift.
class LeadInBreakTests {

    private fun plan(setBreak: Int, leadIn: Int, sets: Int = 3) = SessionPlan(
        handMode = HandMode.bothHands,
        holdSeconds = 10,
        restSeconds = 20,
        setBreakSeconds = setBreak,
        leadInSeconds = leadIn,
        sets = List(sets) { SetPlan(repsPerSide = 2) },
    )

    @Test
    fun theLeadInComesOutOfTheBreak() {
        val slots = PlanMath.sequence(plan(180, 5))
        assertEquals(listOf(175, 175, 0), slots.filter { it.isLastOfSet }.map { it.restAfter })
        assertEquals(listOf(5, 5, 5), slots.filter { it.isFirstOfSet }.map { it.leadInBefore })
    }

    @Test
    fun aLeadInLongerThanTheBreakRunsInFull() {
        val slots = PlanMath.sequence(plan(3, 5))
        assertEquals(listOf(0, 0, 0), slots.filter { it.isLastOfSet }.map { it.restAfter })
        assertEquals(listOf(5, 5, 5), slots.filter { it.isFirstOfSet }.map { it.leadInBefore })
    }

    @Test
    fun noLeadInLeavesTheBreakWhole() {
        val slots = PlanMath.sequence(plan(60, 0))
        assertEquals(listOf(60, 60, 0), slots.filter { it.isLastOfSet }.map { it.restAfter })
    }

    @Test
    fun theTotalMatchesTheSequence() {
        for ((setBreak, leadIn) in listOf(180 to 5, 3 to 5, 60 to 0, 0 to 10)) {
            val p = plan(setBreak, leadIn)
            assertEquals(PlanMath.sequence(p).sumOf { it.totalSeconds }, PlanMath.totalSeconds(p), "$setBreak/$leadIn")
        }
        assertEquals(3 * 45 + 2 * 175, PlanMath.totalSeconds(plan(180, 5)))
    }

    // MARK: - The break's clock runs on into the lead-in

    private data class Reading(val resting: Boolean, val leadIn: Boolean, val setBreak: Boolean, val seconds: Int?)

    /// A gauge-free session ticked every quarter second: the clock each tick shows, and
    /// every rest tick cue with whether it came from a set break.
    private fun run(p: SessionPlan, until: Double): Pair<List<Reading>, List<Pair<Boolean, Int>>> {
        val runner = SessionRunner(plan = p, timerOnly = true)
        val readings = mutableListOf<Reading>()
        val restTicks = mutableListOf<Pair<Boolean, Int>>()
        var t = 0.0
        var cues = runner.handle(RunnerEvent.Start, t)
        while (t <= until) {
            cues.filterIsInstance<RunnerCue.RestTick>().forEach { restTicks += runner.isSetBreak to it.secondsRemaining }
            readings += Reading(runner.phase is RunnerPhase.Resting, runner.phase is RunnerPhase.LeadIn,
                runner.isSetBreak, runner.secondsRemaining(t))
            t += 0.25
            cues = runner.handle(RunnerEvent.Tick, t)
        }
        return readings to restTicks
    }

    /// Two sets of two 2 s pulls, 3 s between them, a 12 s break and a 4 s lead-in: the
    /// break rests 8 s.
    private fun shortPlan(setBreak: Int = 12, leadIn: Int = 4) = plan(setBreak, leadIn).copy(
        holdSeconds = 2,
        restSeconds = 3,
        sets = List(2) { SetPlan(repsPerSide = 2) },
    )

    @Test
    fun theSetBreakCountsDownToTheNextSet() {
        val (readings, restTicks) = run(shortPlan(), 24.0)
        val breakClock = readings.filter { it.resting && it.setBreak }.mapNotNull { it.seconds }
        assertEquals(12, breakClock.first(), "the break starts on the whole break")
        assertEquals(5, breakClock.last(), "and hands over just above the lead-in")
        val handover = readings.indexOfLast { it.resting && it.setBreak } + 1
        assertTrue(readings[handover].leadIn)
        assertEquals(4, readings[handover].seconds, "the lead-in carries the same countdown on")
        assertEquals((12 downTo 5).toList(), restTicks.filter { it.first }.map { it.second },
            "no 3-2-1 before the lead-in's own")
    }

    @Test
    fun aRestBetweenRepsStillCountsToZero() {
        val (readings, restTicks) = run(shortPlan(), 24.0)
        val repRest = readings.filter { it.resting && !it.setBreak }.mapNotNull { it.seconds }
        assertEquals(3, repRest.first())
        assertEquals(1, repRest.last())
        assertEquals(listOf(3, 2, 1), restTicks.filter { !it.first }.map { it.second })
    }

    @Test
    fun withNoLeadInTheBreakCountsToZero() {
        val (readings, restTicks) = run(shortPlan(setBreak = 6, leadIn = 0), 20.0)
        val breakClock = readings.filter { it.resting && it.setBreak }.mapNotNull { it.seconds }
        assertEquals(6, breakClock.first())
        assertEquals(1, breakClock.last())
        assertEquals(listOf(6, 5, 4, 3, 2, 1), restTicks.filter { it.first }.map { it.second })
    }

    @Test
    fun thePausedBreakAndTheSystemCountdownReadToTheNextSet() {
        val runner = SessionRunner(plan = shortPlan(), timerOnly = true)
        var t = 0.0
        runner.handle(RunnerEvent.Start, t)
        while (!runner.isSetBreak) {
            t += 0.25
            runner.handle(RunnerEvent.Tick, t)
        }
        assertEquals(12.0, runner.countdownRemainingInterval(t)!!, 1e-9)
        runner.handle(RunnerEvent.Pause, t + 2)
        assertEquals(10, runner.secondsRemaining(t + 30), "a paused break holds its reading")
        assertEquals(10.0, runner.countdownRemainingInterval(t + 30)!!, 1e-9)
    }
}
