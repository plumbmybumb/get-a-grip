// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/// `HandMode.alternateRounds`: the hands swap every pull and each has a rest of its own, which
/// starts when that hand lets go and runs on whatever the other hand does. The timing, and how
/// rested each hand reads. Translated from Tests/RestPerHandTests.swift.
class RestPerHandTests {

    private val grips = listOf(GripSpec(edgeMM = 20), GripSpec(edgeMM = 15, fingers = FingerSet.frontTwo))

    /// 10 s holds and 20 s of rest for each hand.
    private fun plan(
        perSide: Int = 3,
        sets: Int = 1,
        hold: Int = 10,
        rest: Int = 20,
        setBreak: Int = 60,
        leadIn: Int = 0,
        first: Side = Side.left,
        mode: HandMode = HandMode.alternateRounds,
    ) = SessionPlan(
        sets = List(sets) { SetPlan(grip = grips[it % 2], repsPerSide = perSide) },
        handMode = mode,
        startingHand = first,
        holdSeconds = hold,
        restSeconds = rest,
        setBreakSeconds = setBreak,
        leadInSeconds = leadIn,
    )

    /// What the driver takes to load the edge, and then to let go of it.
    private val taking = 0.15625
    private val lettingGo = 0.03125

    private fun started(plan: SessionPlan, timerOnly: Boolean = false) =
        SessionDriver(plan, timerOnly = timerOnly).apply { send(RunnerEvent.Start) }

    private fun assertFill(session: SessionDriver, left: Double, right: Double, message: String = "") {
        assertEquals(left, session.recovery(Side.left), 1e-6, "left $message")
        assertEquals(right, session.recovery(Side.right), 1e-6, "right $message")
    }

    private fun assertRest(session: SessionDriver, seconds: Double, after: Int, message: String = "") {
        assertEquals(RunnerPhase.Resting(after), session.runner.phase, message)
        assertEquals(seconds, session.runner.countdownRemainingInterval(session.now) ?: -1.0, 1e-6, message)
    }

    private fun gaps(plan: SessionPlan, set: Int = 0, reps: Int, timerOnly: Boolean = false) =
        List(reps) { PlanMath.gapAfter(rep = it, set = set, plan = plan, timerOnly = timerOnly) }

    // MARK: - What the climber sees

    /// The right hand's pull is rest for the left one, so 20 s of rest is a 10 s wait.
    @Test
    fun theOtherHandsPullCountsAsRest() {
        val session = started(plan())
        session.pull()
        assertEquals(RunnerPhase.Releasing(0), session.runner.phase, "LET GO first")
        session.letGo()
        assertEquals(RunnerPhase.Armed(1), session.runner.phase, "right has not pulled yet, so it is rested")
        session.pull(); session.letGo()
        assertRest(session, 10 - taking - lettingGo, after = 1)
        assertEquals(10, session.runner.secondsRemaining(session.now))
        assertEquals(10, session.runner.countdownTotalSeconds)
        assertFalse(session.runner.isHandSwitch)
    }

    /// However long one hand is on the edge or awaited, the other is owed 20 s and no more.
    @Test
    fun aLongerPullLeavesTheOtherHandLessToWait() {
        for ((busy, left) in listOf(12.0 to 8.0, 15.0 to 5.0, 19.0 to 1.0, 19.25 to 0.75, 19.75 to 0.0, 20.0 to 0.0, 25.0 to 0.0)) {
            val session = started(plan())
            session.pull(); session.letGo()
            val letGo = session.now
            session.pull()
            while (session.now - letGo < busy - lettingGo) session.sample(20.0)
            session.letGo()
            if (left > 0) assertRest(session, left, after = 1, "$busy s")
            else assertEquals(RunnerPhase.Armed(2), session.runner.phase, "$busy s: rested, so straight on")
        }
    }

    /// Eight seconds to take hold of the edge are rest for the hand that is off it.
    @Test
    fun aSlowGrabIsRestForTheOtherHand() {
        val session = started(plan())
        session.pull(); session.letGo()
        session.wait(8.0)
        assertFill(session, 8.0 / 20, 1.0)
        session.pull(); session.letGo()
        assertRest(session, 2 - taking - lettingGo, after = 1)
    }

    /// And over a whole session, however uneven the pulls are.
    @Test
    fun aHandNeverPullsBeforeItsOwnRestIsOver() {
        val session = started(plan(perSide = 5, rest = 25))
        val letGo = mutableMapOf<Side, Double>()
        for (pull in 0 until 10) {
            val side = session.runner.currentSlot!!.side
            letGo[side]?.let { assertTrue(session.now - it >= 24.5, "pull $pull") }
            session.wait(listOf(0.0, 3.0, 0.5, 7.0)[pull % 4])
            session.pull()
            session.hold(20.0, listOf(0.0, 2.0, 6.0)[pull % 3])
            session.letGo()
            letGo[side] = session.now
            while (session.runner.phase is RunnerPhase.Resting) session.wait(0.25)
        }
        assertTrue(session.runner.isFinished)
    }

    /// With nothing in the way each hand rests exactly what was typed.
    @Test
    fun eachHandRestsWhatWasTyped() {
        for (rest in listOf(15, 20, 30)) {
            val session = started(plan(rest = rest))
            val letGo = mutableMapOf<Side, Double>()
            for (pull in 0 until 6) {
                val side = session.runner.currentSlot!!.side
                letGo[side]?.let {
                    val extra = if (pull % 2 == 0) 0.0 else 2 * (taking + lettingGo)
                    assertEquals(rest.toDouble(), session.now - it, 0.25 + extra, "rest $rest, pull $pull")
                }
                session.pull(); session.letGo()
                letGo[side] = session.now
                while (session.runner.phase is RunnerPhase.Resting) session.wait(0.25)
            }
            assertTrue(session.runner.isFinished)
        }
    }

    /// A rest no longer than the other hand's pull is over by the time it is needed.
    @Test
    fun aRestShorterThanThePullNeedsNoCountdown() {
        for (rest in listOf(0, 5, 10)) {
            val session = started(plan(rest = rest))
            for (pull in 0 until 6) {
                assertEquals(RunnerPhase.Armed(pull), session.runner.phase, "rest $rest")
                session.pull()
                if (pull < 5) assertEquals(RunnerPhase.Releasing(pull), session.runner.phase, "LET GO first")
                session.letGo()
            }
            assertTrue(session.runner.isFinished)
            assertFalse(session.cues.any { it is RunnerCue.RestTick })
        }
    }

    @Test
    fun aSetsOwnRestIsThatSetsRestPerHand() {
        val own = plan(perSide = 2).let { it.copy(sets = it.sets.map { set -> set.copy(restSeconds = 90) }) }
        assertEquals(listOf(0, 80, 0), gaps(own, reps = 3))
        val session = started(own)
        session.pull(); session.letGo(); session.pull(); session.letGo()
        assertRest(session, 80 - taking - lettingGo, after = 1)
    }

    // MARK: - Pause, a lost gauge and skipping

    @Test
    fun onlyPauseStopsAHandsRest() {
        val session = started(plan())
        session.pull(); session.letGo()
        session.wait(6.0)
        assertFill(session, 6.0 / 20, 1.0, "while the right hand is awaited")
        session.hold(20.0, 2.0)
        session.sample(0.2)
        session.wait(2.0)
        assertFill(session, (10 + lettingGo) / 20, 1.0, "while it has slipped")
        session.send(RunnerEvent.ConnectionLost)
        session.wait(2.0)
        session.send(RunnerEvent.ConnectionRestored)
        assertFill(session, (12 + lettingGo) / 20, 1.0, "while the gauge is gone")
        session.send(RunnerEvent.Pause)
        session.wait(60.0)
        assertFill(session, (12 + lettingGo) / 20, 1.0, "paused")
        session.send(RunnerEvent.Resume)
        session.wait(1.0)
        assertFill(session, (13 + lettingGo) / 20, 1.0)
        session.wait(30.0)
        assertFill(session, 1.0, 1.0, "rested")
        session.pull(); session.letGo()
        assertEquals(RunnerPhase.Armed(2), session.runner.phase)
    }

    /// Both rests stand still in a pause, the one on the clock and the one behind it.
    @Test
    fun aPausedRestGoesOnWhereItWas() {
        val session = started(plan())
        session.pull(); session.letGo(); session.pull(); session.letGo()
        session.wait(4.0)
        session.send(RunnerEvent.Pause)
        session.wait(60.0)
        val left = 14 + taking + lettingGo
        assertFill(session, left / 20, 4.0 / 20)
        session.send(RunnerEvent.Resume)
        assertRest(session, 20 - left, after = 1)
        session.wait(1.0)
        assertFill(session, (left + 1) / 20, 5.0 / 20)
    }

    @Test
    fun losingTheGaugeAtLetGoStartsThatHandsRest() {
        val session = started(plan())
        session.pull(); session.letGo(); session.pull()
        assertEquals(RunnerPhase.Releasing(1), session.runner.phase)
        session.send(RunnerEvent.ConnectionLost)
        assertRest(session, 10 - taking, after = 1)
        assertEquals(0.0, session.recovery(Side.right))
    }

    /// Back with the load still on: the hand never let go, so its rest starts when it does.
    @Test
    fun aHandFoundStillOnTheEdgeStartsItsRestWhenItLetsGo() {
        val session = started(plan())
        session.pull()
        session.send(RunnerEvent.ConnectionLost)
        assertEquals(RunnerPhase.Armed(1), session.runner.phase)
        session.wait(4.0)
        session.send(RunnerEvent.ConnectionRestored)
        session.hold(20.0, 2.0)
        assertEquals(RunnerPhase.Releasing(0), session.runner.phase)
        session.letGo()
        assertFill(session, left = 0.0, right = 1.0)
        session.pull(); session.letGo()
        assertRest(session, 10 - taking - lettingGo, after = 1)
    }

    /// "Start the rest when I let go" is off and the other hand is nearly rested: whatever
    /// counts down is shorter than coming off the edge, so its pull waits for that.
    @Test
    fun aPullNeverStartsOnTheOtherHandsLoad() {
        for (rest in listOf(12, 15, 20)) {
            val session = started(plan(rest = rest).copy(waitForReleaseBeforeRest = false))
            session.pull(); session.letGo(); session.wait(rest - 11.0)
            session.pull()
            assertEquals(RunnerPhase.Resting(1), session.runner.phase, "$rest")
            repeat(96) { session.sample(20.0); session.send(RunnerEvent.Tick) }
            assertEquals(RunnerPhase.Releasing(1), session.runner.phase, "$rest")
            assertEquals(2, session.runner.results.size, "$rest")
            session.letGo()
            assertEquals(RunnerPhase.Armed(2), session.runner.phase, "$rest")
            session.pull(12.0)
            assertEquals(12.0, session.runner.results[2].peakKg, "$rest")
        }
    }

    /// The same with the gauge gone at LET GO: nobody saw the hand come off.
    @Test
    fun aPullNeverStartsOnALoadFromBeforeTheLinkWent() {
        val session = started(plan(rest = 12))
        session.pull(); session.letGo(); session.wait(1.0)
        session.pull()
        assertEquals(RunnerPhase.Releasing(1), session.runner.phase)
        session.send(RunnerEvent.ConnectionLost)
        assertEquals(RunnerPhase.Resting(1), session.runner.phase)
        session.wait(2.0)
        assertEquals(RunnerPhase.Armed(2), session.runner.phase)
        session.send(RunnerEvent.ConnectionRestored)
        session.hold(20.0, 1.0)
        assertEquals(RunnerPhase.Releasing(1), session.runner.phase)
        session.letGo()
        assertEquals(RunnerPhase.Armed(2), session.runner.phase)
        assertFill(session, left = 1.0, right = 0.0)
    }

    /// A hand that was only asked to pull has nothing to rest from.
    @Test
    fun aLostLinkNeverEmptiesAHandThatHasNotPulled() {
        val session = started(plan())
        session.pull(); session.letGo(); session.wait(20.0)
        assertEquals(RunnerPhase.Armed(1), session.runner.phase)
        session.send(RunnerEvent.ConnectionLost)
        session.send(RunnerEvent.SkipRep)
        session.send(RunnerEvent.ConnectionRestored)
        session.hold(20.0, 1.0)
        session.letGo()
        assertEquals(RunnerPhase.Armed(2), session.runner.phase)
        assertFill(session, left = 1.0, right = 1.0)
    }

    /// With no break and no lead-in, the next grip is announced before the pull ends, but only
    /// if its hand will really be rested by then.
    @Test
    fun theNextGripIsAnnouncedEarlyOnlyWhenNothingWillCountDown() {
        for ((late, announced) in listOf(0.0 to false, 15.0 to true)) {
            val session = started(plan(perSide = 1, sets = 2, setBreak = 0))
            session.pull(); session.letGo(); session.wait(late)
            session.hold(20.0, 6.0)
            assertEquals(null, session.runner.upcomingGrip)
            session.hold(20.0, 2.0)
            assertEquals(if (announced) grips[1] else null, session.runner.upcomingGrip, "$late s late")
        }
    }

    /// Skipping a pull that never started changes nothing about what a hand has rested.
    @Test
    fun aSkippedPullLeavesEachHandWithItsOwnRest() {
        // Right skipped 3 s after left let go: left still needs its 17.
        val session = started(plan())
        session.pull(); session.letGo(); session.wait(3.0)
        session.send(RunnerEvent.SkipRep)
        assertRest(session, 17.0, after = 1)
        // Left skipped too, so right is next, and it has not pulled at all.
        session.wait(2.0)
        session.send(RunnerEvent.SkipRep)
        assertEquals(RunnerPhase.Armed(3), session.runner.phase)
        assertFill(session, 5.0 / 20, 1.0)
    }

    @Test
    fun aPullSkippedHalfwayStartsThatHandsRest() {
        val session = started(plan())
        session.hold(20.0, 4.0)
        session.letGo()
        assertFill(session, 1.0, 1.0, "slipped: by phase, not by force")
        session.send(RunnerEvent.SkipRep)
        assertEquals(RunnerPhase.Armed(1), session.runner.phase, "right is rested")
        assertFill(session, 0.0, 1.0)
    }

    @Test
    fun skippingFromLetGoOwesTheHandOnTheEdgeItsWholeRest() {
        val session = started(plan())
        session.pull(); session.letGo(); session.pull()
        session.send(RunnerEvent.SkipRep)
        assertEquals(RunnerPhase.Releasing(2), session.runner.phase, "left's pull skipped, right still on the edge")
        assertEquals(Side.right, session.runner.handOnEdge)
        session.letGo()
        assertRest(session, 20.0, after = 2)
    }

    @Test
    fun skipSetOwesNoRest() {
        val session = started(plan(perSide = 2, sets = 2, leadIn = 5))
        session.wait(5.0)
        session.hold(20.0, 4.0)
        session.letGo()
        session.send(RunnerEvent.SkipSet)
        assertEquals(RunnerPhase.LeadIn(4), session.runner.phase)
        assertFill(session, 0.0, 1.0)
        session.wait(5.0)
        assertEquals(RunnerPhase.Armed(4), session.runner.phase)
        assertFill(session, 5.0 / 20, 1.0)
    }

    // MARK: - Between sets

    /// The break is the one typed, its lead-in inside it, and the hands are rested long before.
    @Test
    fun aSetBreakRunsItsOwnLength() {
        val session = started(plan(perSide = 1, sets = 2, leadIn = 5))
        session.wait(5.0)
        session.pull(); session.letGo(); session.pull(); session.letGo()
        assertTrue(session.runner.isSetBreak)
        assertEquals(60, session.runner.secondsRemaining(session.now))
        session.wait(20.0)
        assertFill(session, 1.0, 1.0)
        session.wait(35.0)
        assertEquals(RunnerPhase.LeadIn(2), session.runner.phase)
        assertEquals(60, session.runner.countdownTotalSeconds)
        session.wait(5.0)
        assertEquals(RunnerPhase.Armed(2), session.runner.phase)
    }

    /// A break too short for the hand that starts the next set waits for that hand.
    @Test
    fun aBreakShorterThanTheRestWaitsForTheHand() {
        for ((leadIn, setBreak) in listOf(0 to 0, 0 to 3, 5 to 3, 5 to 0)) {
            val short = plan(perSide = 1, sets = 2, rest = 30, setBreak = setBreak, leadIn = leadIn)
            val session = started(short)
            session.wait(leadIn.toDouble())
            session.pull(); session.letGo()
            val letGo = session.now
            session.pull(); session.letGo()
            val total = session.runner.countdownTotalSeconds
            assertEquals(20, total, "$leadIn, $setBreak")
            while (session.runner.phase.isCountingDown) {
                assertEquals(total, session.runner.countdownTotalSeconds, "one countdown")
                session.wait(0.25)
            }
            assertEquals(30.0, session.now - letGo, 0.25)
            assertEquals(20 - leadIn, PlanMath.sequence(short)[1].restAfter)
            assertEquals(listOf(0, 20), gaps(short, reps = 2))
        }
    }

    // MARK: - Without a gauge

    /// The next pull starts by itself there, so the hands always get 5 s to swap.
    @Test
    fun withoutAGaugeTheHandsGetFiveSecondsToSwap() {
        // rest: the waits, and which of them are no longer than a swap.
        val every = List(5) { true }
        val everyOther = List(5) { it % 2 == 0 }
        for ((rest, waits, swaps) in listOf(
            Triple(30, listOf(5, 15, 5, 15, 5), everyOther),
            Triple(20, listOf(5, 5, 5, 5, 5), every),
            Triple(12, listOf(5, 5, 5, 5, 5), every),
            Triple(3, listOf(3, 3, 3, 3, 3), every),
            Triple(0, emptyList(), emptyList()),
        )) {
            val session = started(plan(rest = rest), timerOnly = true)
            val seen = mutableListOf<Int>()
            val swapped = mutableListOf<Boolean>()
            var last: RunnerPhase? = null
            while (!session.runner.isFinished && session.now < 600) {
                val phase = session.runner.phase
                if (phase != last && phase is RunnerPhase.Resting) {
                    seen += session.runner.countdownTotalSeconds ?: -1
                    swapped += session.runner.isHandSwitch
                    session.send(RunnerEvent.Pause)
                    assertEquals(swapped.last(), session.runner.isHandSwitch, "a pause keeps the card it was on")
                    session.send(RunnerEvent.Resume)
                }
                last = phase
                session.wait(0.25)
            }
            assertEquals(waits, seen, "rest $rest")
            assertEquals(swaps, swapped, "rest $rest")
            assertEquals(PlanMath.totalSeconds(plan(rest = rest), timerOnly = true).toDouble(), session.now)
        }
    }

    @Test
    fun withAGaugeThereIsNoSwap() {
        val session = started(plan(perSide = 2, sets = 2, rest = 5))
        for (pull in 0 until 7) {
            session.pull(); session.letGo()
            assertFalse(session.runner.isHandSwitch)
            assertEquals(if (pull == 3) RunnerPhase.Resting(3) else RunnerPhase.Armed(pull + 1), session.runner.phase)
            session.wait(60.0)
        }
    }

    // MARK: - What the routine says it takes

    @Test
    fun theRoutinesOwnNumbers() {
        // 10 on, 20 of rest per hand, six per side: a round is 30 s, and the last one 20.
        val six = plan(perSide = 6)
        for ((timerOnly, seconds) in listOf(false to 170, true to 175)) {
            assertEquals(seconds, PlanMath.setSeconds(six.sets[0], six, timerOnly))
            assertEquals(seconds, PlanMath.totalSeconds(six, timerOnly))
        }
        val two = plan(sets = 2, leadIn = 5)
        assertEquals(listOf(0, 10, 0, 10, 0, 60), gaps(two, set = 0, reps = 6))
        assertEquals(listOf(0, 10, 0, 10, 0, 0), gaps(two, set = 1, reps = 6))
        // Only what runs takes the lead-in out of the break.
        assertEquals(listOf(0, 10, 0, 10, 0, 55, 0, 10, 0, 10, 0, 0), PlanMath.sequence(two).map { it.restAfter })
        // A hand's rest runs on into the next set, so it is told by the whole walk.
        val even = plan(perSide = 2, sets = 2, rest = 60, setBreak = 30)
        val uneven = even.copy(sets = listOf(even.sets[0], even.sets[1].copy(holdSeconds = 5)))
        assertEquals(listOf(0, 50, 0, 50), gaps(uneven, set = 0, reps = 4))
        assertEquals(listOf(5, 50, 5, 0), gaps(uneven, set = 1, reps = 4))
        assertEquals(listOf(0, 170), gaps(plan(perSide = 1, sets = 2, rest = 180, leadIn = 5), reps = 2), "longer than the break")
        assertEquals(0, PlanMath.gapAfter(rep = 6, set = 0, plan = two), "no such pull")
        assertEquals(0, PlanMath.gapAfter(rep = 0, set = 2, plan = two), "no such set")
        val emptied = plan(perSide = 1, sets = 3)
            .let { it.copy(sets = it.sets.mapIndexed { i, set -> if (i == 1) set.copy(repsPerSide = 0) else set }) }
        assertEquals(60, PlanMath.gapAfter(rep = 1, set = 0, plan = emptied))
        assertEquals(0, PlanMath.gapAfter(rep = 1, set = 1, plan = emptied), "the emptied set is no set")
    }

    /// Whole-second ticks without a gauge: a perfect session, and how long it takes.
    private fun perfect(plan: SessionPlan): Int {
        val runner = SessionRunner(plan, timerOnly = true)
        runner.handle(RunnerEvent.Start, 0.0)
        var second = 0
        while (!runner.isFinished && second < 10_000) runner.handle(RunnerEvent.Tick, (++second).toDouble())
        return second
    }

    /// Uneven sets and breaks shorter than a rest: the second hand's rest runs on into the next
    /// set, and the time the routine states is still the time it takes.
    @Test
    fun aRestRunsOnIntoTheNextSet() {
        val uneven = plan(perSide = 1, sets = 3, rest = 40, setBreak = 0)
            .let { it.copy(sets = it.sets.mapIndexed { i, set -> if (i == 1) set.copy(holdSeconds = 2) else set }) }
        assertEquals(listOf(0, 30, 8, 30, 0, 0), PlanMath.sequence(uneven).map { it.restAfter })
        assertEquals(perfect(uneven), PlanMath.totalSeconds(uneven, timerOnly = true))
    }

    /// Holds and rests of a set's own, breaks and lead-ins of any length.
    @Test
    fun theTimeARoutineStatesIsTheTimeItTakes() {
        val random = kotlin.random.Random(16)
        repeat(400) {
            val some = plan(perSide = 1 + random.nextInt(3), sets = 1 + random.nextInt(4), hold = 1 + random.nextInt(12),
                rest = random.nextInt(45), setBreak = random.nextInt(40), leadIn = random.nextInt(8),
                first = if (random.nextBoolean()) Side.left else Side.right)
            val own = some.copy(sets = some.sets.map {
                it.copy(holdSeconds = if (random.nextBoolean()) 1 + random.nextInt(20) else null,
                    restSeconds = if (random.nextBoolean()) random.nextInt(60) else null)
            })
            assertEquals(perfect(own), PlanMath.totalSeconds(own, timerOnly = true), "$own")
        }
    }

    @Test
    fun theOtherHandModesKeepTheirTiming() {
        for (mode in HandMode.entries.filter { it != HandMode.alternateRounds }) {
            val other = plan(perSide = 4, sets = 2, leadIn = 5, mode = mode)
            val reps = PlanMath.repCount(other.sets[0], mode)
            assertEquals(List(reps - 1) { 20 } + 60, gaps(other, reps = reps), "$mode")
            assertEquals(5 + reps * 10 + (reps - 1) * 20, PlanMath.setSeconds(other.sets[0], other), "$mode")
        }
    }

    @Test
    fun theModeSurvivesAShareCodeAndAStoredPlan() {
        val text = assertNotNull(BlobCodec.encode(plan()))
        assertTrue("\"handMode\":\"alternateRounds\"" in text)
        assertEquals(HandMode.alternateRounds, BlobCodec.decode(text) { SessionPlan.fromJson(it) }?.handMode)
    }

    // MARK: - How rested a hand reads

    @Test
    fun bothHandsAreFullUntilTheirFirstPull() {
        val session = SessionDriver(plan(leadIn = 5))
        assertFill(session, 1.0, 1.0, "connecting")
        session.send(RunnerEvent.Start)
        assertFill(session, 1.0, 1.0, "lead-in")
        session.wait(5.0)
        assertFill(session, 1.0, 1.0, "armed")
        session.hold(20.0, 5.0)
        assertFill(session, 1.0, 1.0, "pulling")
        session.pull()
        assertFill(session, 1.0, 1.0, "at LET GO")
        session.letGo()
        assertFill(session, 0.0, 1.0)
    }

    /// The last pull of a hand is followed by rest like any other.
    @Test
    fun aHandThatIsDoneRefillsAndKeepsItsGrip() {
        val session = started(plan(perSide = 1))
        session.pull(); session.letGo(); session.wait(10.0)
        assertFill(session, 10.0 / 20, 1.0)
        assertEquals(grips[0], session.runner.handGrip(Side.left))
    }

    @Test
    fun aHandStillGrippingWhenItsCountdownStartsIsResting() {
        val session = started(plan(rest = 30).copy(waitForReleaseBeforeRest = false))
        session.pull(); session.letGo(); session.pull()
        assertEquals(RunnerPhase.Resting(1), session.runner.phase)
        session.hold(20.0, 3.0)
        assertEquals(3.0 / 30, session.recovery(Side.right), 1e-6)
    }

    /// Without a gauge, all the way through: a hand never goes down except when it lets go.
    @Test
    fun theFillOnlyEverRisesUntilTheHandLetsGo() {
        val hands = listOf(Side.left, Side.right)
        for (first in hands) {
            val session = started(plan(sets = 2, leadIn = 5, first = first), timerOnly = true)
            val before = hands.associateWith { session.recovery(it) }.toMutableMap()
            while (!session.runner.isFinished && session.now < 600) {
                val recorded = session.runner.results.size
                session.wait(0.25)
                for (side in hands) {
                    val fill = session.recovery(side)
                    val letGo = session.runner.results.size > recorded && session.runner.results.last().side == side
                    if (letGo && !session.runner.isFinished) assertEquals(0.0, fill)
                    else if (!letGo) assertTrue(fill >= before.getValue(side) - 1e-9)
                    before[side] = fill
                    if (session.runner.phase is RunnerPhase.Working && session.runner.currentSlot?.side == side) {
                        assertEquals(1.0, fill)
                    }
                }
            }
            assertTrue(session.runner.isFinished)
        }
    }

    @Test
    fun otherModesHaveNoHandsToFill() {
        for (mode in HandMode.entries.filter { it != HandMode.alternateRounds }) {
            val session = started(plan(mode = mode))
            session.pull(); session.letGo()
            assertNull(session.runner.handRecovery(Side.left, session.now), "$mode")
            assertNull(session.runner.handGrip(Side.left), "$mode")
            assertFalse(session.runner.isHandSwitch, "$mode")
        }
    }

    // MARK: - The grip on each hand

    @Test
    fun eachHandShowsItsOwnNextGrip() {
        val session = SessionDriver(plan(perSide = 1, sets = 2))
        fun hands() = listOf(session.runner.handGrip(Side.left), session.runner.handGrip(Side.right))
        assertEquals(listOf(grips[0], grips[0]), hands(), "connecting")
        session.send(RunnerEvent.Start)
        session.pull()
        assertEquals(listOf(grips[0], grips[0]), hands(), "left is holding it")
        session.letGo()
        assertEquals(listOf(grips[1], grips[0]), hands(), "left's next pull is in the second set")
        session.pull()
        assertEquals(listOf(grips[1], grips[0]), hands(), "right is still holding it")
        session.letGo()
        assertEquals(listOf(grips[1], grips[1]), hands(), "in the break both show the next set")
        session.send(RunnerEvent.Pause)
        assertEquals(listOf(grips[1], grips[1]), hands())
    }
}
