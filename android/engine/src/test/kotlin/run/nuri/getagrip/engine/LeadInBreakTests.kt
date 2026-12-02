// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 s0nia.

package run.nuri.getagrip.engine

import kotlin.test.Test
import kotlin.test.assertEquals

/// The next set's lead-in counts down inside the break between sets. Translated from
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
}
