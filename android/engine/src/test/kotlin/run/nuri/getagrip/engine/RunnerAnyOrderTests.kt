// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.engine

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/// The timing rules hold whatever order things happen in: random routines, each driven through
/// random pulls, waits, skips, pauses and link drops. The seed is fixed, so a failure repeats,
/// and the Swift engine runs the same sessions. Translated from Tests/RunnerAnyOrderTests.swift.
class RunnerAnyOrderTests {

    /// SplitMix64, in both languages.
    private class Dice(private var state: ULong) {
        fun roll(sides: Int): Int {
            state += 0x9E3779B97F4A7C15u
            var z = state
            z = (z xor (z shr 30)) * 0xBF58476D1CE4E5B9u
            z = (z xor (z shr 27)) * 0x94D049BB133111EBu
            return ((z xor (z shr 31)) % sides.toULong()).toInt()
        }

        fun <T> pick(vararg options: T): T = options[roll(options.size)]
    }

    private fun randomPlan(dice: Dice): SessionPlan {
        val mode = dice.pick(
            HandMode.alternateRounds, HandMode.alternateRounds,
            HandMode.alternateEachRep, HandMode.alternateEachSet, HandMode.bothHands,
        )
        val sets = List(1 + dice.roll(3)) {
            val band = dice.pick(null, null, 1.0..1.5, 15.0..25.0)
            SetPlan(repsPerSide = 1 + dice.roll(3), targetLoKg = band?.start, targetHiKg = band?.endInclusive)
        }
        return SessionPlan(
            sets = sets,
            handMode = mode,
            startingHand = dice.pick(Side.left, Side.right),
            holdSeconds = 1 + dice.roll(3),
            restSeconds = dice.pick(0, 0, 3, 5, 8),
            setBreakSeconds = dice.pick(0, 3, 6, 9),
            leadInSeconds = dice.pick(0, 0, 3, 5),
            thresholdKg = dice.pick(2.0, 2.0, 1.0, 0.5),
            waitForReleaseBeforeRest = dice.roll(2) == 0,
        )
    }

    /// Whose load is on the edge, from the readings alone. A pull never starts on the other
    /// hand's, not even one from before the link went.
    private class Edge {
        var holder: Side? = null
            private set

        /// The last reading came over a live link. One that did not says nothing about now.
        var isKnown = true
            private set

        fun follow(event: RunnerEvent, was: Before, now: SessionRunner, started: Boolean, linkUp: Boolean, name: String) {
            when (event) {
                is RunnerEvent.Sample -> {
                    isKnown = linkUp
                    val next = now.slots.getOrNull(was.results) ?: return
                    val line = minOf(
                        SessionRunner.releaseLine(now.plan.thresholdKg),
                        maxOf(0.5, next.targetBand?.start ?: now.plan.thresholdKg),
                    )
                    if (event.sample.kg < line) holder = null
                    if (started) assertTrue(holder == null || holder == next.side, "$name: started on the $holder hand")
                    val pulls = was.phase is RunnerPhase.Armed || was.phase is RunnerPhase.Working
                    if (pulls && event.sample.kg >= line && holder == null) holder = next.side
                }
                else -> Unit
            }
            // A typed rest outlasts the release. What a hand's own rest has left may not.
            if (now.countdownTotalSeconds != null && now.plan.handMode != HandMode.alternateRounds) holder = null
        }
    }

    /// What `check` compares a step against; the runner itself moves on.
    private class Before(session: SessionDriver) {
        val phase = session.runner.phase
        val slot = session.runner.currentSlot
        val cues = session.cues.size
        val results = session.runner.results.size
        val total = session.runner.countdownTotalSeconds
        val isBreak = session.runner.isSetBreak || session.runner.isBreakLeadIn
        val fraction = session.runner.phaseRemainingFraction(session.now)
        val left = session.recovery(Side.left)
        val right = session.recovery(Side.right)
        val time = session.now
    }

    @Test
    fun theRulesHoldInAnyOrderOfEvents() {
        for (seed in 0 until 300) {
            val dice = Dice(seed.toULong())
            val plan = randomPlan(dice)
            val timerOnly = dice.roll(5) == 0
            val session = SessionDriver(plan, timerOnly = timerOnly)
            var linkUp = !timerOnly
            val edge = Edge()
            var waived = false

            fun step(move: Int) {
                when (move) {
                    in 0..<6 -> session.sample(dice.pick(0.0, 0.2, 1.2, 1.7, 3.0, 20.0, 20.0, 20.0))
                    in 6..<10 -> session.wait(0.25)
                    10 -> session.send(RunnerEvent.SkipRep)
                    11 -> session.send(if (dice.roll(3) == 0) RunnerEvent.SkipSet else RunnerEvent.Tick)
                    12 -> session.send(RunnerEvent.Pause)
                    13, 14 -> session.send(RunnerEvent.Resume)
                    15 -> {
                        session.send(RunnerEvent.ConnectionLost)
                        linkUp = false
                    }
                    else -> {
                        session.send(RunnerEvent.ConnectionRestored)
                        linkUp = !timerOnly
                    }
                }
            }

            session.send(RunnerEvent.Start)
            for (turn in 0 until 60) {
                if (session.runner.isFinished) break
                val move = dice.roll(17)
                // Long enough in one place for a hold or a rest to end.
                for (again in 0 until if (move < 10) 1 + dice.roll(60) else 1) {
                    if (session.runner.isFinished) break
                    val before = Before(session)
                    step(move)
                    if (session.runner.results.size > before.results) waived = session.last == RunnerEvent.SkipSet
                    check(session, before, skipped = move == 10 || move == 11, linkUp = linkUp,
                        edge = edge, waived = waived, name = "seed $seed")
                    if (!timerOnly) {
                        val started = RunnerCue.RepStarted in session.cues.drop(before.cues)
                        edge.follow(session.last, before, session.runner, started, linkUp, "seed $seed")
                    }
                }
            }

            // And it can always be finished, by pulling when asked and letting go when asked.
            session.send(RunnerEvent.Resume)
            session.send(RunnerEvent.ConnectionRestored)
            var left = 20_000
            while (!session.runner.isFinished && left-- > 0) {
                val phase = session.runner.phase
                when {
                    !timerOnly && (phase is RunnerPhase.Armed || phase is RunnerPhase.Working) ->
                        session.sample(session.runner.currentSlot?.targetBand?.let { (it.start + it.endInclusive) / 2 } ?: 20.0)
                    phase is RunnerPhase.Releasing -> session.sample(0.0)
                    else -> session.wait(0.25)
                }
            }
            assertTrue(session.runner.isFinished, "seed $seed is stuck in ${session.runner.phase}")
            assertEquals(session.runner.slots.size, session.runner.results.size, "seed $seed")
        }
    }

    private fun check(
        session: SessionDriver, was: Before, skipped: Boolean, linkUp: Boolean, edge: Edge, waived: Boolean,
        name: String,
    ) {
        val now = session.runner
        val new = session.cues.drop(was.cues)

        assertFalse(RunnerCue.RestTick(0) in new || RunnerCue.LeadInTick(0) in new, "$name: a countdown of 0 s")
        if (now.phase is RunnerPhase.Releasing) assertTrue(linkUp, "$name: LET GO that nothing can observe")

        // A pull handed straight over to the other hand never finds this one still loaded. (Skip
        // set may come back round to the hand on the edge, which is one continuous hold.)
        val slot = now.currentSlot
        if (slot != null && was.slot != null && was.slot.side != slot.side && linkUp &&
            was.total == null && RunnerCue.Armed(slot.side) in new &&
            edge.isKnown && edge.holder != null && edge.holder != slot.side
        ) {
            assertTrue(
                now.currentKg < maxOf(0.5, slot.targetBand?.start ?: now.plan.thresholdKg),
                "$name: ${slot.side} armed on the other hand's load",
            )
        }

        // One countdown keeps one length, from a set break into its lead-in, and only runs down.
        val total = now.countdownTotalSeconds
        if (!skipped && was.isBreak && total != null) {
            assertEquals(was.total, total, name)
            assertTrue((now.phaseRemainingFraction(session.now) ?: 2.0) <= (was.fraction ?: 0.0) + 1e-9, name)
        }

        if (now.plan.handMode != HandMode.alternateRounds) return
        // Nobody is asked to pull with more than half a second of their own rest to go, except
        // after Skip set, which owes no rest.
        if (!waived && slot != null && (RunnerCue.Armed(slot.side) in new || RunnerCue.RepStarted in new)) {
            val level = if (slot.side == Side.left) was.left else was.right
            val left = (1 - level) * now.plan.restSeconds - (session.now - was.time)
            assertTrue(left < 0.5 + 1e-9, "$name: ${slot.side} asked to pull with $left s of rest to go")
        }
        for ((side, previous) in listOf(Side.left to was.left, Side.right to was.right)) {
            val level = session.recovery(side)
            assertTrue(level in 0.0..1.0, "$name: $side at $level")
            if (skipped || now.isFinished) continue
            // A hand empties only by letting go of a pull or a LET GO of its own.
            if (previous < 1 || was.phase == now.phase) {
                assertTrue(level >= previous - 1e-9, "$name: $side fell in ${now.phase}")
            }
            if (was.phase == now.phase && now.phase.isPaused) {
                assertTrue(abs(level - previous) <= 1e-9, "$name: $side moved while paused")
            }
        }
    }
}
