// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/// `HandMode.alternateRounds`: one rep is a pull on each hand, the second as soon as the first has let go,
/// and the typed rest only after both. The timing, and how recovered each hand reads.
/// Translated from Tests/RestAfterBothHandsTests.swift.
class RestAfterBothHandsTests {

    /// What the driver takes to load the edge, and then to let go of it. No clock runs, and the
    /// other hand rests.
    private val taking = 0.15625
    private val handover = 0.1875

    private val grips = listOf(GripSpec(edgeMM = 20), GripSpec(edgeMM = 15, fingers = FingerSet.frontTwo))

    /// 10 s holds and a 20 s rest, so each hand rests 10 + 20 = 30 s.
    private fun rounds(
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

    private fun assertFill(session: SessionDriver, left: Double, right: Double, message: String = "") {
        assertEquals(left, session.recovery(Side.left), 1e-6, "left $message")
        assertEquals(right, session.recovery(Side.right), 1e-6, "right $message")
    }

    private fun gaps(plan: SessionPlan, set: Int, reps: Int, timerOnly: Boolean = false) =
        List(reps) { PlanMath.gapAfter(rep = it, set = set, plan = plan, timerOnly = timerOnly) }

    // MARK: - The gaps

    @Test
    fun theRestComesOnlyAfterTheSecondHand() {
        val plan = rounds(sets = 2, leadIn = 5)
        for ((timerOnly, between) in listOf(false to 0, true to 5)) {
            val rep = listOf(between, 20, between, 20, between)
            assertEquals(rep + 60, gaps(plan, set = 0, reps = 6, timerOnly = timerOnly))
            assertEquals(rep + 0, gaps(plan, set = 1, reps = 6, timerOnly = timerOnly))
            // Only what runs takes the lead-in out of the break.
            assertEquals(rep + 55 + rep + 0, PlanMath.sequence(plan, timerOnly = timerOnly).map { it.restAfter })
        }
        assertEquals(0, PlanMath.gapAfter(rep = 6, set = 0, plan = plan), "no such pull")
        assertEquals(0, PlanMath.gapAfter(rep = 0, set = 2, plan = plan), "no such set")
    }

    @Test
    fun theSwitchIsNeverLongerThanTheRest() {
        for ((rest, expected) in listOf(0 to listOf(0, 0, 0), 3 to listOf(3, 3, 3), 5 to listOf(5, 5, 5), 6 to listOf(5, 6, 5))) {
            assertEquals(expected, gaps(rounds(perSide = 2, rest = rest), set = 0, reps = 3, timerOnly = true))
        }
    }

    @Test
    fun aSetsOwnRestIsTheOneAfterBothHands() {
        val plan = rounds(perSide = 2).let { it.copy(sets = it.sets.map { set -> set.copy(restSeconds = 90) }) }
        assertEquals(listOf(0, 90, 0), gaps(plan, set = 0, reps = 3))
    }

    @Test
    fun gapsCountTheSetsThatRun() {
        val three = rounds(perSide = 1, sets = 3)
        val plan = three.copy(sets = three.sets.mapIndexed { i, set -> if (i == 1) set.copy(repsPerSide = 0) else set })
        assertEquals(60, PlanMath.gapAfter(rep = 1, set = 0, plan = plan))
        assertEquals(0, PlanMath.gapAfter(rep = 1, set = 1, plan = plan), "the emptied set is no set")
    }

    @Test
    fun theOtherHandModesKeepTheirTiming() {
        for (mode in HandMode.entries.filter { it != HandMode.alternateRounds }) {
            val plan = rounds(perSide = 4, sets = 2, leadIn = 5, mode = mode)
            val reps = PlanMath.repCount(plan.sets[0], mode)
            assertEquals(List(reps - 1) { 20 } + 60, gaps(plan, set = 0, reps = reps), "$mode")
            assertEquals(5 + reps * 10 + (reps - 1) * 20, PlanMath.setSeconds(plan.sets[0], plan), "$mode")
        }
    }

    /// 12 pulls of 10 s and five rests of 20 s, and without a gauge six switches of 5 s.
    @Test
    fun howLongSixPerSideOfTenOnTwentyOffTakes() {
        val plan = rounds(perSide = 6)
        for ((timerOnly, seconds) in listOf(false to 220, true to 250)) {
            assertEquals(seconds, PlanMath.setSeconds(plan.sets[0], plan, timerOnly))
            assertEquals(seconds, PlanMath.totalSeconds(plan, timerOnly))
            assertEquals(seconds, PlanMath.sequence(plan, timerOnly = timerOnly).sumOf { it.totalSeconds })
        }
    }

    /// With a gauge a 10 s rest after 10 s pulls is 20 s for each hand, and on top of that only
    /// the moment it takes to let go and load the edge, twice.
    @Test
    fun withAGaugeTheOtherHandPullsAsSoonAsTheFirstLetsGo() {
        for (rest in listOf(10, 20)) {
            val session = SessionDriver(rounds(rest = rest))
            session.send(RunnerEvent.Start)
            val ended = mutableMapOf<Side, Double>()
            for (pull in 0 until 6) {
                val side = session.runner.currentSlot!!.side
                val armed = session.now
                session.pull()
                ended[side]?.let { assertEquals(10.0 + rest + 2 * handover, armed + taking - it, 1e-9, "pull $pull") }
                ended[side] = session.now
                assertTrue(session.runner.phase is RunnerPhase.Releasing || pull == 5, "LET GO first, pull $pull")
                session.letGo()
                if (pull % 2 == 0) assertEquals(RunnerPhase.Armed(pull + 1), session.runner.phase)
                else session.wait(rest.toDouble())
            }
            assertTrue(session.runner.isFinished)
        }
    }

    @Test
    fun withoutAGaugeEachHandRestsThirtyFiveSeconds() {
        for (first in listOf(Side.left, Side.right)) {
            val session = SessionDriver(rounds(first = first), timerOnly = true)
            session.send(RunnerEvent.Start)
            val ended = mutableMapOf<Side, Double>()
            val rested = mutableListOf<Double>()
            while (!session.runner.isFinished && session.now < 300) {
                val seen = session.cues.size
                session.wait(0.25)
                for (cue in session.cues.drop(seen)) {
                    if (cue is RunnerCue.RepEnded) ended[session.runner.results.last().side] = session.now
                    if (cue == RunnerCue.RepStarted) {
                        ended[session.runner.currentSlot!!.side]?.let { rested += session.now - it }
                    }
                }
            }
            assertEquals(listOf(35.0, 35.0, 35.0, 35.0), rested, "$first first")
            assertEquals(List(3) { listOf(first, first.other) }.flatten(), session.runner.results.map { it.side })
            assertEquals(115.0, session.now, "60 s of holds, three switches and two rests")
        }
    }

    @Test
    fun theModeSurvivesAShareCodeAndAStoredPlan() {
        val text = assertNotNull(BlobCodec.encode(rounds()))
        assertTrue("\"handMode\":\"alternateRounds\"" in text)
        assertEquals(HandMode.alternateRounds, BlobCodec.decode(text) { SessionPlan.fromJson(it) }?.handMode)
    }

    // MARK: - The switch, and a skipped first pull

    @Test
    fun theSwitchIsOnlyTheGapBetweenTheTwoHandsWithoutAGauge() {
        val session = SessionDriver(rounds(perSide = 2, sets = 2), timerOnly = true)
        session.send(RunnerEvent.Start)
        val seen = List(7) {
            while (session.runner.phase !is RunnerPhase.Resting) {
                assertFalse(session.runner.isHandSwitch)
                session.wait(0.25)
            }
            val switching = session.runner.isHandSwitch
            assertEquals(if (it == 3) 60 else if (switching) 5 else 20, session.runner.countdownTotalSeconds)
            session.send(RunnerEvent.Pause)
            assertEquals(switching, session.runner.isHandSwitch, "a pause keeps the card it was on")
            session.send(RunnerEvent.Resume)
            while (session.runner.phase is RunnerPhase.Resting) session.wait(0.25)
            switching
        }
        assertEquals(listOf(true, false, true, false, true, false, true), seen)
    }

    @Test
    fun withAGaugeThereIsNoSwitch() {
        val session = SessionDriver(rounds(perSide = 2, sets = 2))
        session.send(RunnerEvent.Start)
        for (pull in 0 until 7) {
            session.pull()
            assertEquals(RunnerPhase.Releasing(pull), session.runner.phase)
            session.letGo()
            assertFalse(session.runner.isHandSwitch)
            assertEquals(if (pull % 2 == 0) RunnerPhase.Armed(pull + 1) else RunnerPhase.Resting(pull), session.runner.phase)
            session.wait(60.0)
        }
    }

    @Test
    fun aSkippedFirstPullIsFollowedByTheFullRest() {
        // Skipped while it was running, and let go.
        val session = SessionDriver(rounds())
        session.send(RunnerEvent.Start)
        session.hold(20.0, 4.0)
        session.letGo()
        session.send(RunnerEvent.SkipRep)
        assertEquals(RunnerPhase.Resting(0), session.runner.phase)
        assertEquals(20, session.runner.secondsRemaining(session.now))
        assertEquals(20, session.runner.countdownTotalSeconds)
        assertFalse(session.runner.isHandSwitch)
        session.wait(19.75)
        assertEquals(RunnerPhase.Resting(0), session.runner.phase)
        session.wait(0.25)
        assertEquals(RunnerPhase.Armed(1), session.runner.phase)
    }

    @Test
    fun theFullRestAlsoFollowsASkipFromLetGoAndALostLink() {
        for (loseLink in listOf(false, true)) {
            val session = SessionDriver(rounds())
            session.send(RunnerEvent.Start)
            session.pull(); session.letGo()
            session.pull()
            assertEquals(RunnerPhase.Releasing(1), session.runner.phase)
            session.send(RunnerEvent.SkipRep)
            assertEquals(RunnerPhase.Releasing(2), session.runner.phase, "still on the edge")
            if (loseLink) session.send(RunnerEvent.ConnectionLost) else session.letGo()
            assertEquals(RunnerPhase.Resting(2), session.runner.phase)
            assertEquals(20, session.runner.secondsRemaining(session.now))
            assertFalse(session.runner.isHandSwitch)
        }
    }

    @Test
    fun aSkippedSecondPullIsFollowedByTheRestAsUsual() {
        val session = SessionDriver(rounds())
        session.send(RunnerEvent.Start)
        session.pull(); session.letGo()
        session.send(RunnerEvent.SkipRep)
        assertEquals(RunnerPhase.Resting(1), session.runner.phase)
        assertEquals(20, session.runner.countdownTotalSeconds)
    }

    // MARK: - How recovered a hand is

    @Test
    fun bothHandsAreFullUntilTheirFirstPull() {
        val session = SessionDriver(rounds(leadIn = 5))
        assertFill(session, 1.0, 1.0, "connecting")
        session.send(RunnerEvent.Start)
        assertFill(session, 1.0, 1.0, "lead-in")
        session.wait(5.0)
        assertFill(session, 1.0, 1.0, "armed")
    }

    @Test
    fun oneRoundOfEmptyingAndRefilling() {
        val session = SessionDriver(rounds())
        session.send(RunnerEvent.Start)
        session.hold(20.0, 5.0)
        assertFill(session, 1.0, 1.0, "left pulling, right not started")
        session.sample(0.2)
        assertFill(session, 1.0, 1.0, "slipped: by phase, not by force")
        session.pull()
        assertEquals(RunnerPhase.Releasing(0), session.runner.phase)
        assertFill(session, 1.0, 1.0, "let go")

        session.letGo()
        assertEquals(RunnerPhase.Armed(1), session.runner.phase)
        assertFill(session, 0.0, 1.0, "right armed")

        session.pull()
        assertFill(session, (10 + taking) / 30, 1.0, "right at let go")
        session.letGo()
        assertFill(session, (10 + handover) / 30, 0.0, "the rest starts")
        session.wait(10.0)
        assertFill(session, (20 + handover) / 30, 10.0 / 30)
        session.wait(10.0)
        assertFill(session, 1.0, 20.0 / 30, "left armed")

        session.pull(); session.letGo()
        assertFill(session, 0.0, 1.0, "right armed again")
    }

    /// However long somebody takes to load the right hand, the left one is resting.
    @Test
    fun theUnloadedHandGoesOnRestingWhileTheOtherIsAwaited() {
        val session = SessionDriver(rounds())
        session.send(RunnerEvent.Start)
        session.pull(); session.letGo()
        assertEquals(RunnerPhase.Armed(1), session.runner.phase)
        session.wait(12.0)
        assertFill(session, 12.0 / 30, 1.0)
        session.send(RunnerEvent.Pause)
        session.wait(9.0)
        assertFill(session, 12.0 / 30, 1.0, "only Pause stops it")
        session.send(RunnerEvent.Resume)
        session.wait(3.0)
        assertFill(session, 15.0 / 30, 1.0)
        session.wait(60.0)
        assertFill(session, 1.0, 1.0, "rested enough, however late the pull")

        session.pull()
        assertFill(session, 1.0, 1.0)
        session.letGo()
        assertEquals(20, session.runner.secondsRemaining(session.now), "the rest is still the one typed")
        assertFill(session, 1.0, 0.0)
        session.wait(20.0)
        session.pull(); session.letGo()
        assertFill(session, 0.0, 1.0, "and the next round starts over")
    }

    @Test
    fun itAlsoRestsWhileTheOtherSlipsHoldsOnOrLosesTheGauge() {
        val session = SessionDriver(rounds())
        session.send(RunnerEvent.Start)
        session.pull(); session.letGo()
        session.hold(20.0, 2.0)
        val before = session.recovery(Side.left)
        session.sample(0.2)
        session.wait(3.0)
        assertEquals(before + 3.0 / 30, session.recovery(Side.left), 1e-6, "slipped")
        session.send(RunnerEvent.ConnectionLost)
        session.wait(2.0)
        assertEquals(before + 5.0 / 30, session.recovery(Side.left), 1e-6, "no gauge")
        session.send(RunnerEvent.ConnectionRestored)
        session.pull()
        val atLetGo = session.recovery(Side.left)
        session.hold(20.0, 4.0)
        assertEquals(atLetGo + 4.0 / 30, session.recovery(Side.left), 1e-6, "still on the edge at LET GO")
        assertEquals(1.0, session.recovery(Side.right))
    }

    @Test
    fun theOtherHandsHoldCountsBySecondsHeld() {
        val session = SessionDriver(rounds())
        session.send(RunnerEvent.Start)
        session.pull(); session.letGo()
        while (session.runner.heldSeconds < 4) session.sample(20.0)
        val held = session.runner.heldSeconds
        assertFill(session, (taking + held) / 30, 1.0)
        session.send(RunnerEvent.Pause)
        session.wait(9.0)
        assertFill(session, (taking + held) / 30, 1.0, "paused")
    }

    @Test
    fun aPausedRestReadsAgainstThePause() {
        val session = SessionDriver(rounds())
        session.send(RunnerEvent.Start)
        session.pull(); session.letGo()
        session.pull(); session.letGo(); session.wait(4.0)
        session.send(RunnerEvent.Pause)
        session.wait(60.0)
        assertFill(session, (14 + handover) / 30, 4.0 / 30)
        session.send(RunnerEvent.Resume)
        session.wait(1.0)
        assertFill(session, (15 + handover) / 30, 5.0 / 30)
    }

    @Test
    fun aHandWithNothingLeftIsEmpty() {
        val session = SessionDriver(rounds(perSide = 1))
        session.send(RunnerEvent.Start)
        session.pull(); session.letGo()
        assertFill(session, 0.0, 1.0)
        session.hold(20.0, 5.0)
        assertFill(session, 0.0, 1.0, "it stays empty")
        session.pull()
        assertTrue(session.runner.isFinished)
        assertFill(session, 0.0, 0.0)
        assertEquals(grips[0], session.runner.handGrip(Side.left), "and keeps the grip it held")
    }

    /// 60 s with a 5 s lead-in counts as 60: left 10 + 60, right 60 + 10.
    @Test
    fun aSetBreakCountsOnceWithItsLeadIn() {
        val session = SessionDriver(rounds(perSide = 1, sets = 2, leadIn = 5))
        session.send(RunnerEvent.Start); session.wait(5.0)
        session.pull(); session.letGo()
        session.pull(); session.letGo()
        assertFill(session, (10 + handover) / 70, 0.0, "the break starts")
        session.wait(55.0)
        assertEquals(RunnerPhase.LeadIn(2), session.runner.phase)
        assertFill(session, (65 + handover) / 70, 55.0 / 70, "into its lead-in without a jump")
        session.wait(5.0)
        assertFill(session, 1.0, 60.0 / 70)
    }

    /// Left skipped before its second pull: from its first pull to its third are 10 + 20,
    /// the FULL rest of 20 after the skip, 10 + 20. Its own skipped hold is not rest.
    @Test
    fun aPullSkippedBeforeItStartedDoesNotEmptyTheHand() {
        val session = SessionDriver(rounds())
        session.send(RunnerEvent.Start)
        session.pull(); session.letGo()
        session.pull(); session.letGo(); session.wait(20.0)
        assertFill(session, 1.0, 20.0 / 30)
        session.send(RunnerEvent.SkipRep)
        assertEquals(RunnerPhase.Resting(2), session.runner.phase)
        assertFill(session, (30 + handover) / 80, 30.0 / 50, "a skip may move the level")
        session.wait(20.0)
        assertFill(session, (50 + handover) / 80, 1.0)
    }

    @Test
    fun aPullSkippedAfterItStartedDoesEmptyTheHand() {
        val session = SessionDriver(rounds())
        session.send(RunnerEvent.Start)
        session.hold(20.0, 4.0)
        session.letGo()
        assertFill(session, 1.0, 1.0, "slipped")
        session.send(RunnerEvent.SkipRep)
        assertFill(session, 0.0, 1.0)
        session.wait(20.0)
        assertFill(session, 20.0 / 50, 1.0, "20 + 10 + 20 from there to its next pull")
    }

    @Test
    fun aHandStillGrippingWhenItsCountdownStartsIsResting() {
        val session = SessionDriver(rounds().copy(waitForReleaseBeforeRest = false))
        session.send(RunnerEvent.Start)
        session.pull(); session.letGo()
        session.pull()
        assertEquals(RunnerPhase.Resting(1), session.runner.phase)
        session.sample(20.0)
        assertFill(session, (10 + handover) / 30, 0.03125 / 30)
    }

    /// Skip set runs through every pull it skips, and the hand rests across all of it.
    @Test
    fun skipSetLeavesTheLeadInStillToRest() {
        val session = SessionDriver(rounds(perSide = 2, sets = 2, leadIn = 5))
        session.send(RunnerEvent.Start); session.wait(5.0)
        session.hold(20.0, 4.0)
        session.send(RunnerEvent.SkipSet)
        assertEquals(RunnerPhase.LeadIn(4), session.runner.phase)
        // 20 + 10 + 20 + 20 + 10 + 60: both first pulls count as skipped.
        assertFill(session, 135.0 / 140, 1.0)
        session.wait(5.0)
        assertFill(session, 1.0, 1.0)
    }

    @Test
    fun afterASkipAtLetGoTheFillAndTheGripStayWithTheHandOnTheEdge() {
        val session = SessionDriver(rounds(perSide = 1, sets = 2))
        session.send(RunnerEvent.Start)
        session.pull(); session.letGo()
        session.pull()
        session.send(RunnerEvent.SkipRep)
        assertEquals(RunnerPhase.Releasing(2), session.runner.phase, "the left hand's pull was skipped")
        assertEquals(1.0, session.recovery(Side.right), "but it is the right hand on the edge")
        assertEquals(grips[0], session.runner.handGrip(Side.right), "still on the first set's grip")
        assertEquals(0.0, session.recovery(Side.left), "the left hand has nothing left")
        session.letGo()
        // 60 + 10 + 20 from its first pull to its second, of which only the 20 are to come.
        assertEquals(70.0 / 90, session.recovery(Side.right), 1e-6)
        assertEquals(grips[1], session.runner.handGrip(Side.right))
    }

    /// Without a gauge, all the way through: a hand never goes down except when it lets go.
    @Test
    fun theFillOnlyEverRisesUntilTheHandLetsGo() {
        val hands = listOf(Side.left, Side.right)
        for (first in hands) {
            val session = SessionDriver(rounds(sets = 2, leadIn = 5, first = first), timerOnly = true)
            session.send(RunnerEvent.Start)
            val before = hands.associateWith { session.recovery(it) }.toMutableMap()
            while (!session.runner.isFinished && session.now < 600) {
                val recorded = session.runner.results.size
                session.wait(0.25)
                for (side in hands) {
                    val fill = session.recovery(side)
                    val letGo = session.runner.results.size > recorded && session.runner.results.last().side == side
                    if (letGo) assertEquals(0.0, fill) else assertTrue(fill >= before.getValue(side) - 1e-9)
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
            val session = SessionDriver(rounds(mode = mode))
            session.send(RunnerEvent.Start)
            session.pull(); session.letGo()
            assertNull(session.runner.handRecovery(Side.left, session.now), "$mode")
            assertNull(session.runner.handGrip(Side.left), "$mode")
            assertFalse(session.runner.isHandSwitch, "$mode")
        }
    }

    // MARK: - The grip on each hand

    @Test
    fun eachHandShowsItsOwnNextGrip() {
        val session = SessionDriver(rounds(perSide = 1, sets = 2))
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
