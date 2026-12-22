// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/// When the session holds LET GO between two pulls, and what follows it.
///
/// Something counts down: the routine's own choice. Nothing does and the other hand is
/// next: always. Nothing does and the same hand is next: never. No gauge or no link: never.
/// Translated from Tests/LetGoRuleTests.swift.
class LetGoRuleTests {

    private fun plan(
        perSide: Int = 2,
        sets: Int = 1,
        rest: Int = 0,
        setBreak: Int = 0,
        leadIn: Int = 0,
        mode: HandMode = HandMode.alternateEachRep,
        waits: Boolean = true,
        band: ClosedFloatingPointRange<Double>? = null,
        threshold: Double = 2.0,
    ) = SessionPlan(
        sets = List(sets) {
            SetPlan(repsPerSide = perSide, targetLoKg = band?.start, targetHiKg = band?.endInclusive)
        },
        handMode = mode,
        holdSeconds = 3,
        restSeconds = rest,
        setBreakSeconds = setBreak,
        leadInSeconds = leadIn,
        thresholdKg = threshold,
        waitForReleaseBeforeRest = waits,
    )

    /// Started, first pull held to its end, and still on the edge.
    private fun afterFirstPull(plan: SessionPlan, kg: Double = 20.0) = SessionDriver(plan).apply {
        send(RunnerEvent.Start)
        wait(plan.leadInSeconds.toDouble())
        pull(kg)
    }

    // MARK: - Nothing counts down

    /// The 0 s bug: the right hand's pull was armed, and started, on the left hand's load.
    @Test
    fun noRestBeforeTheOtherHandAlwaysWaitsForLetGo() {
        for (mode in listOf(HandMode.alternateEachRep, HandMode.alternateRounds)) {
            for (waits in listOf(true, false)) {
                val session = afterFirstPull(plan(mode = mode, waits = waits))
                assertEquals(RunnerPhase.Releasing(0), session.runner.phase, "$mode $waits")
                session.hold(20.0, 5.0)
                assertEquals(RunnerPhase.Releasing(0), session.runner.phase, "for as long as it takes")
                assertFalse(RunnerCue.Armed(Side.right) in session.cues)
                assertNull(session.runner.countdownTotalSeconds)
                session.letGo()
                assertEquals(RunnerPhase.Armed(1), session.runner.phase, "no countdown of 0 s in between")
                assertEquals<RunnerCue>(RunnerCue.Armed(Side.right), session.cues.last())
            }
        }
    }

    @Test
    fun noRestBeforeTheSameHandIsOneContinuousHold() {
        assertEquals(RunnerPhase.Armed(1), afterFirstPull(plan(mode = HandMode.bothHands)).runner.phase)
        val session = afterFirstPull(plan(mode = HandMode.alternateEachSet))
        assertEquals(RunnerPhase.Armed(1), session.runner.phase, "left again")
        session.pull()
        assertEquals(RunnerPhase.Releasing(1), session.runner.phase, "but the right hand is next now")
        session.letGo()
        assertEquals(RunnerPhase.Armed(2), session.runner.phase)
    }

    @Test
    fun withNothingCountingDownTheLineIsTheLoadThatWouldStartTheNextPull() {
        // Release is 1.5 kg here, so a 1.2 kg hold used to arm the other hand and start it.
        val session = afterFirstPull(plan(band = 1.0..1.5), kg = 1.2)
        assertEquals(RunnerPhase.Releasing(0), session.runner.phase)
        session.sample(1.0)
        assertEquals(RunnerPhase.Releasing(0), session.runner.phase, "1.0 kg would still start it")
        session.sample(0.95)
        assertEquals(RunnerPhase.Armed(1), session.runner.phase)
    }

    @Test
    fun aHeavyBandKeepsTheSessionsReleaseLine() {
        val session = afterFirstPull(plan(band = 15.0..25.0))
        session.sample(1.6)
        assertEquals(RunnerPhase.Releasing(0), session.runner.phase)
        session.sample(1.4)
        assertEquals(RunnerPhase.Armed(1), session.runner.phase)
    }

    @Test
    fun aVeryLightBandNeverPutsTheLineBelowHalfAKilo() {
        val session = afterFirstPull(plan(band = 0.1..0.8), kg = 0.6)
        assertEquals(RunnerPhase.Releasing(0), session.runner.phase)
        session.sample(0.45)
        assertEquals(RunnerPhase.Armed(1), session.runner.phase)
    }

    /// A 0.5 kg threshold left a release line of zero, which a gauge at rest never falls
    /// below: waiting for it would hold LET GO forever.
    @Test
    fun aThresholdOfHalfAKiloCanStillLetGo() {
        val session = afterFirstPull(plan(threshold = 0.5))
        assertEquals(RunnerPhase.Releasing(0), session.runner.phase)
        session.sample(0.0)
        assertEquals(RunnerPhase.Armed(1), session.runner.phase)
    }

    // MARK: - The release line

    /// Above zero and below the load that starts a pull, for every threshold a routine can
    /// hold; and from 1 kg up exactly the line it always was.
    @Test
    fun theReleaseLineSitsBetweenZeroAndTheThreshold() {
        var last = 0.0
        for (tenths in 1..300) {
            val threshold = tenths / 10.0
            val line = SessionRunner.releaseLine(threshold)
            assertTrue(line >= threshold / 2 && line < threshold, "$threshold: $line")
            assertTrue(line > last, "$threshold: no jump down")
            assertTrue(line - last < 0.101, "$threshold: no jump up")
            if (threshold >= 1) assertEquals(threshold - minOf(2.0, maxOf(0.5, threshold * 0.05)), line, "$threshold")
            last = line
        }
    }

    @Test
    fun comingOffALightThresholdStopsTheClockAndEndsLetGo() {
        for (threshold in listOf(0.5, 0.3, 0.1)) {
            val session = SessionDriver(plan(rest = 20, threshold = threshold))
            session.send(RunnerEvent.Start)
            session.hold(threshold, 1.0)
            assertEquals(RunnerPhase.Working(0), session.runner.phase, "$threshold")
            session.hold(threshold * 0.6, 0.5)
            assertFalse(session.runner.isDropped, "$threshold: lighter, still on the edge")
            val held = session.runner.heldSeconds
            session.hold(0.0, 1.0)
            assertTrue(session.runner.isDropped, "$threshold")
            assertEquals(held, session.runner.heldSeconds, 0.05)
            session.pull(5.0)
            assertEquals(RunnerPhase.Releasing(0), session.runner.phase)
            session.sample(0.0)
            assertEquals(RunnerPhase.Resting(0), session.runner.phase, "$threshold")
        }
    }

    /// "Up to 10 kg" used to start on the gauge's own drift and never stop.
    @Test
    fun aBandFromZeroStillNeedsAPullAndStopsWithoutOne() {
        for (gate in listOf(TargetBandGate.outside, TargetBandGate.below)) {
            val session = SessionDriver(plan(rest = 20, band = 0.0..10.0).withTargetBandGate(gate))
            session.send(RunnerEvent.Start)
            session.hold(0.2, 1.0)
            assertEquals(RunnerPhase.Armed(0), session.runner.phase)
            session.hold(5.0, 1.0)
            assertEquals(RunnerPhase.Working(0), session.runner.phase)
            session.sample(0.2)
            assertTrue(session.runner.isDropped)
        }
    }

    @Test
    fun aLightTargetLineStartsAndStops() {
        for (line in listOf(0.5, 0.75, 1.0)) {
            val session = SessionDriver(plan(rest = 20, band = line..line))
            session.send(RunnerEvent.Start)
            session.hold(line, 1.0)
            assertEquals(RunnerPhase.Working(0), session.runner.phase, "$line")
            session.sample(0.2)
            assertTrue(session.runner.isDropped, "$line")
        }
    }

    @Test
    fun onlyALightHoldBeforeARestKeepsTheOldLine() {
        val session = afterFirstPull(plan(rest = 20, band = 1.0..1.5), kg = 1.2)
        assertEquals(RunnerPhase.Resting(0), session.runner.phase, "below the 1.5 kg release line, as before")
    }

    // MARK: - Something counts down

    @Test
    fun aRestWaitsForLetGoOnlyWhenTheRoutineAsks() {
        assertEquals(RunnerPhase.Releasing(0), afterFirstPull(plan(rest = 20)).runner.phase)
        val session = afterFirstPull(plan(rest = 20, waits = false))
        assertEquals(RunnerPhase.Resting(0), session.runner.phase, "still gripping, and the rest runs")
        assertEquals(20, session.runner.secondsRemaining(session.now))
        session.hold(20.0, 1.0)
        assertEquals(19, session.runner.secondsRemaining(session.now))
    }

    @Test
    fun aBreakTheLeadInSwallowsStillWaitsAndThenCountsIn() {
        for (waits in listOf(true, false)) {
            val session = afterFirstPull(plan(perSide = 1, sets = 2, setBreak = 3, leadIn = 5, waits = waits))
            session.letGo()
            session.pull()
            if (waits) {
                assertEquals(RunnerPhase.Releasing(1), session.runner.phase)
                session.letGo()
            }
            assertEquals(RunnerPhase.LeadIn(2), session.runner.phase, "straight to the lead-in, no 0 s break")
            assertEquals(5, session.runner.secondsRemaining(session.now))
            assertTrue(session.runner.isBreakLeadIn)
            session.wait(5.0)
            assertEquals(RunnerPhase.Armed(2), session.runner.phase)
        }
    }

    // MARK: - No gauge, no link

    @Test
    fun withoutAGaugeThereIsNoLetGoAndNoZeroCountdown() {
        for (mode in HandMode.entries) {
            val session = SessionDriver(plan(sets = 2, mode = mode), timerOnly = true)
            session.send(RunnerEvent.Start)
            session.wait(3.0 * session.runner.slots.size)
            assertTrue(session.runner.isFinished, "$mode: hold after hold, nothing to wait for")
            assertFalse(RunnerCue.RestTick(0) in session.cues)
            assertFalse(RunnerCue.LeadInTick(0) in session.cues)
        }
    }

    @Test
    fun aDeadLinkNeverHoldsLetGo() {
        val session = SessionDriver(plan())
        session.send(RunnerEvent.Start)
        session.hold(20.0, 1.0)
        session.send(RunnerEvent.ConnectionLost)
        session.send(RunnerEvent.SkipRep)
        assertEquals(RunnerPhase.Armed(1), session.runner.phase)
    }

    private class Gap(val name: String, val plan: SessionPlan, val after: RunnerPhase, val seconds: Int?)

    private val gaps = listOf(
        Gap("0 s to the other hand", plan(), RunnerPhase.Armed(1), null),
        Gap("a rest", plan(rest = 20), RunnerPhase.Resting(0), 20),
        Gap(
            "a swallowed break", plan(perSide = 1, sets = 2, setBreak = 3, leadIn = 5, mode = HandMode.bothHands),
            RunnerPhase.LeadIn(1), 5,
        ),
    )

    @Test
    fun losingTheLinkAtLetGoMovesOn() {
        for (gap in gaps) {
            val session = afterFirstPull(gap.plan)
            assertEquals(RunnerPhase.Releasing(0), session.runner.phase, gap.name)
            assertEquals(RunnerCue.ConnectionLost, session.send(RunnerEvent.ConnectionLost).first())
            assertEquals(gap.after, session.runner.phase, gap.name)
            assertEquals(gap.seconds, session.runner.secondsRemaining(session.now), gap.name)
        }
    }

    @Test
    fun losingTheLinkWhileLetGoIsPausedMovesOnBehindThePause() {
        for (gap in gaps) {
            val session = afterFirstPull(gap.plan)
            session.send(RunnerEvent.Pause)
            session.wait(4.0)
            session.send(RunnerEvent.ConnectionLost)
            assertEquals<RunnerPhase>(RunnerPhase.Paused(gap.after), session.runner.phase, gap.name)
            session.wait(4.0)
            assertEquals(gap.seconds, session.runner.secondsRemaining(session.now), "${gap.name}: paused")
            session.send(RunnerEvent.Resume)
            assertEquals(gap.after, session.runner.phase, gap.name)
            assertEquals(gap.seconds, session.runner.secondsRemaining(session.now), "${gap.name}: whole")
            val seconds = gap.seconds ?: continue
            session.wait(seconds.toDouble())
            assertEquals(RunnerPhase.Armed(1), session.runner.phase, gap.name)
        }
    }

    // MARK: - The link is back and the edge is still loaded

    /// Nobody saw the left hand let go, so its load is not the right hand's pull.
    @Test
    fun aReconnectAtLetGoAsksForItAgain() {
        for (mode in listOf(HandMode.alternateEachRep, HandMode.alternateRounds)) {
            val session = afterFirstPull(plan(mode = mode))
            session.send(RunnerEvent.ConnectionLost)
            session.wait(4.0)
            session.send(RunnerEvent.ConnectionRestored)
            assertEquals(RunnerPhase.Armed(1), session.runner.phase, "nothing read yet")
            session.hold(20.0, 2.0)
            assertEquals(RunnerPhase.Releasing(0), session.runner.phase, "$mode")
            session.letGo()
            assertEquals(RunnerPhase.Armed(1), session.runner.phase)
            assertEquals<RunnerCue>(RunnerCue.Armed(Side.right), session.cues.last())
            session.hold(20.0, 1.0)
            assertEquals(RunnerPhase.Working(1), session.runner.phase)
        }
    }

    @Test
    fun lettingGoWhileTheLinkWasDownNeedsNothingMore() {
        val session = afterFirstPull(plan())
        session.send(RunnerEvent.ConnectionLost)
        session.send(RunnerEvent.ConnectionRestored)
        session.letGo()
        assertEquals(RunnerPhase.Armed(1), session.runner.phase)
        session.hold(20.0, 1.0)
        assertEquals(RunnerPhase.Working(1), session.runner.phase)
    }

    @Test
    fun aReconnectBehindAPauseAsksForItToo() {
        // The link comes back before Resume, with a reading or without one; or only after Resume.
        for ((resumesFirst, reads) in listOf(false to true, false to false, true to true)) {
            val session = afterFirstPull(plan())
            session.send(RunnerEvent.Pause)
            session.send(RunnerEvent.ConnectionLost)
            if (resumesFirst) session.send(RunnerEvent.Resume)
            session.send(RunnerEvent.ConnectionRestored)
            if (reads) session.sample(20.0)
            if (!resumesFirst) session.send(RunnerEvent.Resume)
            session.hold(20.0, 1.0)
            assertEquals(RunnerPhase.Releasing(0), session.runner.phase, "resumes first: $resumesFirst, reads: $reads")
            session.letGo()
            assertEquals(RunnerPhase.Armed(1), session.runner.phase)
        }
    }

    @Test
    fun aPullSkippedWithoutALinkAsksForItToo() {
        val session = SessionDriver(plan())
        session.send(RunnerEvent.Start)
        session.hold(20.0, 1.0)
        session.send(RunnerEvent.ConnectionLost)
        session.send(RunnerEvent.SkipRep)
        session.send(RunnerEvent.ConnectionRestored)
        session.hold(20.0, 1.0)
        assertEquals(RunnerPhase.Releasing(0), session.runner.phase, "the left hand never let go")
    }

    /// The right hand's pull was only ever armed on paper, so skipping it leaves the left hand
    /// on the edge, and its own next pull goes on from there.
    @Test
    fun skippingPastTheOtherHandsPullIsOneContinuousHold() {
        // Skipped without a link; or behind a pause, with the load read before Resume.
        for (paused in listOf(false, true)) {
            val session = afterFirstPull(plan())
            if (paused) session.send(RunnerEvent.Pause)
            session.send(RunnerEvent.ConnectionLost)
            if (paused) {
                session.send(RunnerEvent.ConnectionRestored)
                session.sample(20.0)
                session.send(RunnerEvent.Resume)
            }
            session.send(RunnerEvent.SkipRep)
            assertEquals(RunnerPhase.Armed(2), session.runner.phase, "paused: $paused")
            session.send(RunnerEvent.ConnectionRestored)
            session.hold(20.0, 1.0)
            assertEquals(RunnerPhase.Working(2), session.runner.phase, "paused: $paused")
        }
    }

    @Test
    fun aReconnectAsksNothingOfTheSameHandOrAfterACountdown() {
        val same = SessionDriver(plan(mode = HandMode.bothHands))
        same.send(RunnerEvent.Start)
        same.hold(20.0, 1.0)
        same.send(RunnerEvent.ConnectionLost)
        same.send(RunnerEvent.SkipRep)
        same.send(RunnerEvent.ConnectionRestored)
        same.hold(20.0, 1.0)
        assertEquals(RunnerPhase.Working(1), same.runner.phase, "one continuous hold")

        val rested = afterFirstPull(plan(rest = 5))
        rested.send(RunnerEvent.ConnectionLost)
        rested.send(RunnerEvent.ConnectionRestored)
        rested.wait(5.0)
        rested.hold(20.0, 1.0)
        assertEquals(RunnerPhase.Working(1), rested.runner.phase, "five seconds to let go, as before")
    }

    // MARK: - Skip set

    @Test
    fun skipSetWithTheOtherHandLoadedWaitsAndThenArms() {
        for (waits in listOf(true, false)) {
            val session = afterFirstPull(plan(sets = 2, rest = 20, setBreak = 60, waits = waits))
            session.letGo(); session.wait(20.0)
            session.hold(20.0, 1.0)
            assertEquals(RunnerPhase.Working(1), session.runner.phase, "the right hand is on it")
            session.send(RunnerEvent.SkipSet)
            assertEquals(RunnerPhase.Releasing(3), session.runner.phase, "the next set starts with the left")
            session.hold(20.0, 1.0)
            assertFalse(session.runner.isBreakLeadIn)
            session.letGo()
            assertEquals(RunnerPhase.Armed(4), session.runner.phase, "no break is owed")
        }
    }

    @Test
    fun skipSetWithTheNextSetsHandLoadedArmsAtOnce() {
        val session = SessionDriver(plan(sets = 2, rest = 20, setBreak = 60))
        session.send(RunnerEvent.Start)
        session.hold(20.0, 1.0)
        session.send(RunnerEvent.SkipSet)
        assertEquals(RunnerPhase.Armed(4), session.runner.phase)
    }

    @Test
    fun skipSetGoesStraightToALeadInWhateverIsLoaded() {
        for (waits in listOf(true, false)) {
            val session = afterFirstPull(plan(sets = 2, rest = 20, setBreak = 60, leadIn = 5, waits = waits))
            session.letGo(); session.wait(20.0)
            session.hold(20.0, 1.0)
            session.send(RunnerEvent.SkipSet)
            assertEquals(RunnerPhase.LeadIn(4), session.runner.phase)
            assertEquals(5, session.runner.countdownTotalSeconds, "its own countdown")
        }
    }

    @Test
    fun skipSetFromLetGoOwesNothingEither() {
        // The left hand is at LET GO before a rest; skipping the set makes it the next hand.
        val session = afterFirstPull(plan(sets = 2, rest = 20, setBreak = 60))
        assertEquals(RunnerPhase.Releasing(0), session.runner.phase)
        session.send(RunnerEvent.SkipSet)
        assertEquals(RunnerPhase.Armed(4), session.runner.phase)
    }

    /// The set after a skipped one pays its rests and its break as usual.
    @Test
    fun theRestsComeBackAfterSkipSet() {
        val session = SessionDriver(plan(perSide = 1, sets = 3, rest = 20, setBreak = 60))
        session.send(RunnerEvent.Start)
        session.send(RunnerEvent.SkipSet)
        assertEquals(RunnerPhase.Armed(2), session.runner.phase)
        session.pull(); session.letGo()
        assertEquals(RunnerPhase.Resting(2), session.runner.phase)
        assertEquals(20, session.runner.countdownTotalSeconds)
    }

    // MARK: - The hand on the edge

    /// The skipped right-hand pull was never armed, so the left hand is still the one on the
    /// edge and its next pull is the same hand: one continuous hold.
    @Test
    fun aPullSkippedAtLetGoDoesNotChangeTheHandOnTheEdge() {
        val session = afterFirstPull(plan())
        session.send(RunnerEvent.SkipRep)
        assertEquals(RunnerPhase.Armed(2), session.runner.phase)
    }

    @Test
    fun aPullSkippedFromARestDoesNotChangeTheHandOnTheEdge() {
        val session = afterFirstPull(plan(perSide = 1, sets = 2, rest = 20, waits = false))
        assertEquals(RunnerPhase.Resting(0), session.runner.phase)
        session.sample(20.0)
        session.send(RunnerEvent.SkipRep)
        assertEquals(RunnerPhase.Armed(2), session.runner.phase, "left again, still gripping")
    }

    @Test
    fun aPullSkippedWhileArmedDoesChangeIt() {
        val session = SessionDriver(plan(band = 15.0..25.0))
        session.send(RunnerEvent.Start)
        session.hold(8.0, 1.0)
        assertEquals(RunnerPhase.Armed(0), session.runner.phase, "loaded, but under the band")
        session.send(RunnerEvent.SkipRep)
        assertEquals(RunnerPhase.Releasing(0), session.runner.phase)
        session.letGo()
        assertEquals(RunnerPhase.Armed(1), session.runner.phase)
    }

    @Test
    fun aPauseAtLetGoComesBackToLetGo() {
        val session = afterFirstPull(plan())
        session.send(RunnerEvent.Pause)
        session.letGo()
        session.send(RunnerEvent.Resume)
        assertEquals(RunnerPhase.Releasing(0), session.runner.phase)
        session.letGo()
        assertEquals(RunnerPhase.Armed(1), session.runner.phase)
    }
}
