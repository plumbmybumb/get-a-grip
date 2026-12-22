// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.runner

import kotlinx.coroutines.cancel
import run.nuri.getagrip.FakeClock
import run.nuri.getagrip.RecordingProgressorClient
import run.nuri.getagrip.engine.ForceSample
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.HandMode
import run.nuri.getagrip.engine.ProgressorEvent
import run.nuri.getagrip.engine.RunnerEvent
import run.nuri.getagrip.engine.RunnerPhase
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.inertScope
import run.nuri.getagrip.store.DeviceStore
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Use the real engine → RunnerSession publication path. The rest that just
 * started belongs to the completed slot, even while its labels show the next one. */
class RestFocusPresentationTests {
    @Test fun nineSecondsStaysCompactAndTenSecondsUsesRestFocus() {
        for ((rest, expected) in listOf(9 to false, 10 to true)) {
            Harness(rest = rest).use { h ->
                h.session.send(RunnerEvent.SkipRep)
                assertEquals(RunnerPhase.Resting(0), h.session.snapshot.phase)
                assertEquals(rest, h.session.snapshot.scheduledRestSeconds)
                assertEquals(expected, h.session.snapshot.showsRestFocus)
            }
        }
    }

    @Test fun aSetOverrideDeterminesTheLayoutInsteadOfTheRoutineDefault() {
        for ((routine, override, expected) in listOf(Triple(30, 9, false), Triple(3, 10, true))) {
            Harness(rest = routine, firstRest = override).use { h ->
                h.session.send(RunnerEvent.SkipRep)
                assertEquals(override, h.session.snapshot.scheduledRestSeconds)
                assertEquals(expected, h.session.snapshot.showsRestFocus)
            }
        }
    }

    @Test fun setBreakUsesTheCompletedSlotWhileIdentityAndCountsLookAhead() {
        Harness(rest = 3, setBreak = 10, firstRest = 3, nextRest = 3, reps = 1).use { h ->
            h.session.send(RunnerEvent.SkipRep)
            val snapshot = h.session.snapshot
            assertTrue(snapshot.isSetBreak)
            assertEquals(10, snapshot.scheduledRestSeconds)
            assertTrue(snapshot.showsRestFocus)
            assertEquals(15, snapshot.grip?.edgeMM)
            assertEquals(2, snapshot.setNumber)
            assertEquals(1, snapshot.completedRepCount)
            assertEquals(2, snapshot.plannedRepCount)
        }
        Harness(rest = 30, setBreak = 9, nextRest = 45, reps = 1).use { h ->
            h.session.send(RunnerEvent.SkipRep)
            assertEquals(15, h.session.snapshot.grip?.edgeMM)
            assertEquals(9, h.session.snapshot.scheduledRestSeconds)
            assertFalse(h.session.snapshot.showsRestFocus,
                "The upcoming set's long rest cannot enlarge a short set break")
        }
    }

    @Test fun longRestKeepsItsLayoutThroughTheFinalSecondsAndClearsAtTheNextPull() {
        Harness(rest = 10).use { h ->
            h.session.send(RunnerEvent.SkipRep)
            val started = h.clock.uptime
            for ((elapsed, remaining) in listOf(0.0 to 10, 8.0 to 2, 9.0 to 1, 9.999 to 1)) {
                h.clock.uptime = started + elapsed
                h.session.tickNow()
                assertEquals(remaining, h.session.snapshot.secondsShown)
                assertTrue(h.session.snapshot.showsRestFocus, "Keep the layout stable at $remaining seconds")
                assertEquals(10, h.session.snapshot.scheduledRestSeconds)
            }
            assertTrue(h.session.snapshot.copy(secondsShown = 0).showsRestFocus,
                "Only a phase transition can dismiss the rest layout")
            h.clock.uptime = started + 10
            h.session.tickNow()
            assertTrue(h.session.snapshot.phase is RunnerPhase.Working)
            assertFalse(h.session.snapshot.showsRestFocus)
            assertNull(h.session.snapshot.scheduledRestSeconds)
        }
    }

    @Test fun releaseKeepsTheCurrentHandAndPauseRetainsTheUpcomingRest() {
        Harness(rest = 10, mode = HandMode.alternateEachRep, timerOnly = false).use { h ->
            repeat(15) { h.sample(12.0) }
            assertEquals(RunnerPhase.Releasing(0), h.session.snapshot.phase)
            assertEquals(Side.left, h.session.snapshot.side)
            assertNull(h.session.snapshot.scheduledRestSeconds)
            assertFalse(h.session.snapshot.showsRestFocus)
            h.sample(0.0)
            assertEquals(RunnerPhase.Resting(0), h.session.snapshot.phase)
            assertEquals(Side.right, h.session.snapshot.side)
            assertTrue(h.session.snapshot.showsRestFocus)
            h.session.send(RunnerEvent.Pause)
            val frozen = h.session.snapshot
            h.clock.uptime += 30
            h.session.tickNow()
            assertEquals(frozen.secondsShown, h.session.snapshot.secondsShown)
            assertEquals(RunnerPhase.Paused(RunnerPhase.Resting(0)), h.session.snapshot.phase)
            assertTrue(h.session.snapshot.showsRestFocus)
            h.session.send(RunnerEvent.Resume)
            assertTrue(h.session.snapshot.showsRestFocus)
            h.session.send(RunnerEvent.SkipSet)
            assertFalse(h.session.snapshot.showsRestFocus)
            assertNull(h.session.snapshot.scheduledRestSeconds)
        }
    }

    /// The break AND the lead-in it absorbed are one countdown, so the bar and the ring keep one
    /// identity and the fraction never refills on the way.
    @Test fun aBreakAndItsLeadInAreOneCountdownAndAnyOtherLeadInIsItsOwn() {
        Harness(rest = 3, setBreak = 12, reps = 1, leadIn = 5).use { h ->
            assertTrue(h.session.snapshot.phase is RunnerPhase.LeadIn)
            val first = h.session.snapshot.clockIdentity
            assertEquals(1.0, h.session.phaseRemainingFraction)
            h.tick(5.1)
            assertTrue(h.session.snapshot.phase is RunnerPhase.Working)
            assertFalse(h.session.snapshot.clockIdentity == first)
            h.tick(1.1)
            assertTrue(h.session.snapshot.isSetBreak)
            // Seven of its twelve seconds run as REST; the layout goes by the twelve.
            assertEquals(12, h.session.snapshot.scheduledRestSeconds)
            assertTrue(h.session.snapshot.showsRestFocus)
            val breakIdentity = h.session.snapshot.clockIdentity
            var last = h.session.phaseRemainingFraction!!
            while (h.session.snapshot.phase !is RunnerPhase.Working) {
                assertEquals(breakIdentity, h.session.snapshot.clockIdentity, "${h.session.snapshot.phase}")
                assertTrue(h.session.phaseRemainingFraction!! <= last, "the fill never goes back up")
                last = h.session.phaseRemainingFraction!!
                h.tick(0.1)
            }
            assertTrue(last < 0.02, "one fill, from the start of the break to the pull: $last")
        }
        Harness(rest = 3, setBreak = 12, reps = 1, leadIn = 5).use { h ->
            h.tick(5.1)
            val pull = h.session.snapshot.clockIdentity
            h.session.send(RunnerEvent.SkipSet)
            assertTrue(h.session.snapshot.phase is RunnerPhase.LeadIn)
            assertFalse(h.session.snapshot.isBreakLeadIn)
            assertFalse(h.session.snapshot.clockIdentity == pull)
            assertEquals(1.0, h.session.phaseRemainingFraction!!, 1e-9, "a lead-in of its own starts full")
        }
    }

    /// Resting after both hands, the 10 s threshold does not apply: the summary is up for every
    /// gap and every count-in, and gone while a pull is due.
    @Test fun withBothHandsOnScreenEveryGapAndCountInUsesTheSummary() {
        Harness(rest = 6, setBreak = 9, reps = 2, leadIn = 5, mode = HandMode.alternateRounds).use { h ->
            val seen = mutableListOf<Pair<String, Boolean>>()
            repeat(500) {
                val shown = h.session.snapshot
                if (!shown.isFinished) {
                    val name = if (shown.isHandSwitch) "switch" else if (shown.isSetBreak) "break"
                        else shown.phase::class.simpleName!!
                    if (seen.lastOrNull()?.first != name) seen += name to shown.showsRestFocus
                    h.tick(0.1)
                }
            }
            assertEquals(listOf("LeadIn", "Working", "switch", "Working", "Resting", "Working", "switch", "Working",
                "break", "LeadIn", "Working", "switch"), seen.map { it.first }.take(12))
            for ((name, summary) in seen) assertEquals(name != "Working", summary, name)
        }
    }

    /// The two fills are the engine's, one per hand, and stay full in a routine that has none.
    @Test fun eachHandsFillFollowsItsOwnRecovery() {
        Harness(rest = 20, reps = 2, hold = 10, mode = HandMode.alternateRounds).use { h ->
            assertEquals(1f to 1f, h.session.leftRecovery to h.session.rightRecovery)
            h.tick(10.1)
            assertTrue(h.session.snapshot.isHandSwitch)
            assertTrue(h.session.leftRecovery < 0.02f)
            assertEquals(1f, h.session.rightRecovery, "it has not pulled yet")
            h.tick(15.0)
            assertTrue(h.session.snapshot.phase is RunnerPhase.Resting && !h.session.snapshot.isHandSwitch)
            // Left waits 5 + 10 + 20 s, right the same after its own pull.
            assertEquals(15f / 35, h.session.leftRecovery, 0.01f)
            assertTrue(h.session.rightRecovery < 0.02f)
        }
        Harness(mode = HandMode.alternateEachRep).use { h ->
            h.tick(1.5)
            assertEquals(1f to 1f, h.session.leftRecovery to h.session.rightRecovery)
            assertFalse(h.session.snapshot.showsBothHands)
        }
    }

    @Test fun aLingeringDurationCannotShowRestFocusOutsideRest() {
        for (phase in listOf(RunnerPhase.Idle, RunnerPhase.LeadIn(0), RunnerPhase.Armed(0),
            RunnerPhase.Working(0), RunnerPhase.Releasing(0),
            RunnerPhase.Paused(RunnerPhase.Working(0)),
            RunnerPhase.Paused(RunnerPhase.Releasing(0)), RunnerPhase.Finished)) {
            assertFalse(RunnerSnapshot(phase = phase, scheduledRestSeconds = 30).showsRestFocus, "$phase")
        }
        assertFalse(RunnerSnapshot(phase = RunnerPhase.Resting(0)).showsRestFocus)
    }

    private class Harness(rest: Int = 10, setBreak: Int = 30, firstRest: Int? = null,
        nextRest: Int? = null, reps: Int = 2, mode: HandMode = HandMode.bothHands,
        timerOnly: Boolean = true, leadIn: Int = 0, hold: Int = 1) : AutoCloseable {
        val clock = FakeClock()
        private val scope = inertScope()
        private val client = RecordingProgressorClient()
        private val device = DeviceStore(client, scope = scope, clock = clock).also { client.connect() }
        val session = RunnerSession(
            plan = SessionPlan(name = "Rest presentation", sets = listOf(
                SetPlan(grip = GripSpec(edgeMM = 20), repsPerSide = reps, restSeconds = firstRest),
                SetPlan(grip = GripSpec(edgeMM = 15), repsPerSide = reps, restSeconds = nextRest),
            ), handMode = mode, holdSeconds = hold, restSeconds = rest, setBreakSeconds = setBreak,
                leadInSeconds = leadIn, waitForReleaseBeforeRest = true),
            routineName = "Rest presentation", device = device, scope = scope, clock = clock,
            timerOnly = timerOnly,
        ).also { it.begin() }
        private var micros = 0u
        fun sample(kg: Double) {
            clock.uptime += 0.1
            micros += 100_000u
            client.emit(ProgressorEvent.Sample(ForceSample(kg, micros)))
            session.tickNow()
        }
        fun tick(seconds: Double) = repeat((seconds * 10).roundToInt()) { clock.uptime += 0.1; session.tickNow() }
        override fun close() { session.end(); scope.cancel() }
    }
}
