// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import kotlinx.coroutines.cancel
import run.nuri.getagrip.FakeClock
import run.nuri.getagrip.RecordingProgressorClient
import run.nuri.getagrip.engine.FingerSet
import run.nuri.getagrip.engine.ForceSample
import run.nuri.getagrip.engine.GripPosition
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.HandMode
import run.nuri.getagrip.engine.ProgressorEvent
import run.nuri.getagrip.engine.PlanMath
import run.nuri.getagrip.engine.RepOutcome
import run.nuri.getagrip.engine.RunnerEvent
import run.nuri.getagrip.engine.RunnerPhase
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.inertScope
import run.nuri.getagrip.runner.ActivityPublisher
import run.nuri.getagrip.runner.RestFocusPresentation
import run.nuri.getagrip.runner.RunnerSession
import run.nuri.getagrip.runner.SessionActivityPhase
import run.nuri.getagrip.runner.SessionActivityState
import run.nuri.getagrip.store.DeviceStore
import run.nuri.getagrip.ui.runner.RunnerTint
import run.nuri.getagrip.ui.runner.TimeBarMode
import run.nuri.getagrip.ui.runner.handTint
import run.nuri.getagrip.ui.runner.nextHandText
import run.nuri.getagrip.ui.runner.promptText
import run.nuri.getagrip.ui.runner.timeBarMode
import run.nuri.getagrip.ui.theme.LightPalette
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/// What the runner screen and its notification say, whatever order things happen in: random
/// routines driven through random pulls, waits, skips, pauses and link drops, each publish held
/// against the engine's own phase. The seed is fixed, so a failure repeats.
class RunnerScreenAnyOrderTests {

    private class Card : ActivityPublisher {
        override var isRunning = false
        var shown: SessionActivityState? = null
        override fun start(routineName: String, plannedReps: Int, setCount: Int, state: SessionActivityState) {
            isRunning = true
            shown = state
        }
        override fun update(state: SessionActivityState) { shown = state }
        override fun end() { isRunning = false }
    }

    private fun Random.plan() = SessionPlan(
        name = "Any order",
        sets = List(1 + nextInt(3)) {
            SetPlan(
                grip = listOf(GripSpec(20), GripSpec(15, FingerSet.frontTwo, GripPosition.halfCrimp),
                    GripSpec(20, FingerSet.frontTwo, GripPosition.pinch)).random(this),
                repsPerSide = 1 + nextInt(3),
                targetLoKg = 8.0.takeIf { nextBoolean() }, targetHiKg = 12.0,
            ).let { if (it.targetLoKg == null) it.copy(targetHiKg = null) else it }
        },
        handMode = listOf(HandMode.alternateRounds, HandMode.alternateRounds, HandMode.alternateEachRep,
            HandMode.alternateEachSet, HandMode.bothHands).random(this),
        startingHand = listOf(Side.left, Side.right).random(this),
        holdSeconds = 1 + nextInt(3),
        restSeconds = listOf(0, 3, 5, 8, 12).random(this),
        setBreakSeconds = listOf(0, 3, 6, 12).random(this),
        leadInSeconds = listOf(0, 0, 3, 5).random(this),
        waitForReleaseBeforeRest = nextBoolean(),
    )

    /// Every word said while resting per hand: proof that the walks go everywhere.
    private val said = mutableSetOf<String>()

    @Test fun theScreenAndTheCardFollowTheEngineInAnyOrderOfEvents() {
        for (seed in 0 until 400) {
            val random = Random(seed)
            val plan = random.plan()
            val timerOnly = random.nextInt(4) == 0
            val scope = inertScope()
            val clock = FakeClock()
            val client = RecordingProgressorClient()
            val connected = random.nextInt(4) != 0
            val device = DeviceStore(client, scope = scope, clock = clock).also { if (connected) client.connect() }
            val card = Card()
            val session = RunnerSession(plan = plan, routineName = "Any order", device = device, scope = scope,
                clock = clock, timerOnly = timerOnly, activity = card)
            session.begin()
            val watch = Watch(session, card, "seed $seed, $plan, timerOnly $timerOnly")
            watch.check()
            var micros = 0u
            var turns = 0
            while (!session.isFinished && turns++ < 90) {
                val move = random.nextInt(18)
                val load = listOf(0.0, 0.2, 1.7, 5.0, 10.0, 10.0, 10.0, 20.0).random(random)
                repeat(if (move < 11) 1 + random.nextInt(60) else 1) {
                    if (session.isFinished) return@repeat
                    clock.uptime += 0.1
                    clock.wall += 0.1
                    when {
                        move < 11 -> {
                            micros += 100_000u
                            if (!timerOnly && move < 9 && device.state.isConnected) {
                                client.emit(ProgressorEvent.Sample(ForceSample(load, micros)))
                                watch.check()
                            }
                            session.tickNow()
                        }
                        move == 11 -> session.send(RunnerEvent.SkipRep)
                        move == 12 -> if (random.nextInt(3) == 0) session.send(RunnerEvent.SkipSet)
                        move == 13 -> session.send(RunnerEvent.Pause)
                        move < 16 -> session.send(RunnerEvent.Resume)
                        move == 16 -> client.disconnect()
                        else -> if (!device.state.isConnected) client.connect()
                    }
                    watch.check(skipped = move == 11 || move == 12)
                }
            }
            session.end()
            scope.cancel()
        }
        assertEquals(setOf("GET READY", "LEFT — PULL", "RIGHT — PULL", "LEFT", "RIGHT", "RE-GRIP", "EASE OFF",
            "LET GO", "SWITCH", "REST", "SET BREAK", "PAUSED"), said)
    }

    /// Holds one publish against the engine, and against the publish before it.
    private inner class Watch(private val session: RunnerSession, private val card: Card, private val name: String) {
        private var countdown: Pair<Int, Double>? = null
        private var fills = 1f to 1f

        fun check(skipped: Boolean = false) {
            val shown = session.snapshot
            val runner = session.runner
            val phase = runner.phase
            val at = "$name: $phase after ${runner.results.map { it.outcome }}"
            if (runner.isFinished) return
            val running = RestFocusPresentation.running(phase)
            val rounds = runner.plan.handMode == HandMode.alternateRounds
            val slot = when (running) {
                is RunnerPhase.Resting -> runner.slots[running.slot + 1]
                is RunnerPhase.Idle -> runner.slots.first()
                else -> runner.slots[running.slotIndex!!]
            }
            val switching = running is RunnerPhase.Resting && rounds && session.timerOnly && runner.slots[running.slot].let {
                !it.isLastOfSet && runner.countdownTotalSeconds!! <= minOf(5, PlanMath.rest(runner.plan.sets[it.setIndex], runner.plan))
            }
            val setBreak = running is RunnerPhase.Resting && slot.setIndex != runner.slots[running.slot].setIndex

            // One countdown, one identity: it only runs down. A new one starts full.
            val left = session.phaseRemainingFraction
            if (timeBarMode(phase) == TimeBarMode.countdown && left != null) {
                val last = countdown
                if (last?.first == shown.clockIdentity) {
                    assertTrue(left <= last.second + 1e-9, "$at: refilled from ${last.second} to $left")
                } else {
                    assertTrue(left > 0.6, "$at: a new countdown started at $left")
                }
                countdown = shown.clockIdentity to left
            } else countdown = null

            // The rep in its own set, on its own hand.
            val perSide = runner.plan.sets[slot.setIndex].repsPerSide
            val number = if (runner.plan.handMode == HandMode.alternateRounds || runner.plan.handMode == HandMode.alternateEachRep)
                slot.repIndex / 2 + 1 else slot.repIndex % perSide + 1
            assertEquals(number to perSide, shown.rep!!.number to shown.rep.count, at)
            assertEquals(slot.setIndex + 1, shown.setNumber, at)

            // The layout.
            assertEquals(rounds, shown.showsBothHands, at)
            assertEquals(switching, shown.isHandSwitch, at)
            val between = running is RunnerPhase.Idle || running is RunnerPhase.LeadIn || running is RunnerPhase.Resting
            if (rounds) assertEquals(between, shown.showsRestFocus, at)
            else assertEquals(running is RunnerPhase.Resting && runner.countdownTotalSeconds!! >= 10, shown.showsRestFocus, at)

            // The word and its colour, with a gauge that answers.
            val palette = LightPalette
            val word = promptText(shown, timerOnly = false, isConnected = true)
            val tint = RunnerTint.of(shown, palette, session.timerOnly, isConnected = true)
            if (rounds) {
                said += word
                assertEquals(when {
                    phase.isPaused -> "PAUSED"
                    between && running !is RunnerPhase.Resting -> "GET READY"
                    switching -> "SWITCH"
                    setBreak -> "SET BREAK"
                    running is RunnerPhase.Resting -> "REST"
                    running is RunnerPhase.Releasing -> "LET GO"
                    running is RunnerPhase.Armed -> "${slot.side.prompt} — PULL"
                    runner.isDropped -> "RE-GRIP"
                    runner.isOverTarget -> "EASE OFF"
                    else -> slot.side.prompt
                }, word, at)
                if (!runner.linkIsDown || running is RunnerPhase.Idle) assertEquals(when {
                    phase.isPaused -> if (running is RunnerPhase.Idle) tint else palette.armed
                    switching -> palette.armed
                    between -> palette.calm
                    running is RunnerPhase.Working && !runner.isDropped && !runner.isOverTarget -> palette.bleu
                    else -> palette.armed
                }, tint, at)
                assertEquals(if (!between) null else if (slot.side == Side.left) "Left hand next" else "Right hand next",
                    nextHandText(shown), at)
                // Never both hands in the phase's colour, and none of them in a rest.
                val hands = listOf(Side.left, Side.right).filter { handTint(shown, it, palette.alarm, palette) == palette.alarm }
                assertEquals(if (switching) listOf(slot.side) else if (between) emptyList()
                    else listOf(runner.handOnEdge ?: slot.side), hands, at)
            } else {
                assertNull(shown.leftGrip, at)
                assertNull(shown.rightGrip, at)
                assertNotEquals("SWITCH", word, at)
            }

            // Each hand draws its next pull, or what it is holding, and its fill never drops
            // unless it let go.
            if (rounds) for (side in listOf(Side.left, Side.right)) {
                val next = (runner.results.size until runner.slots.size).firstOrNull { runner.slots[it].side == side }
                val grip = if (side == Side.left) shown.leftGrip else shown.rightGrip
                if (runner.handOnEdge != side && next != null) assertEquals(runner.slots[next].grip, grip, at)
                val before = if (side == Side.left) fills.first else fills.second
                val fill = if (side == Side.left) session.leftRecovery else session.rightRecovery
                assertTrue(fill in 0f..1f, at)
                if (runner.handOnEdge == side) assertEquals(1f, fill, at)
                if (!skipped && before < 1f) assertTrue(fill >= before - 1e-6f, "$at: $side fell from $before to $fill")
                // The hand asked to pull has half a second of its own rest left at most. Skip set,
                // before a set's first pull, owes none.
                val skippedInto = slot.isFirstOfSet && runner.results.lastOrNull()?.outcome == RepOutcome.skipped
                if (running is RunnerPhase.Armed && slot.side == side && !skippedInto) {
                    val left = (1 - fill) * runner.plan.restSeconds
                    assertTrue(left < 0.51f, "$at: $side asked to pull with $left s of rest to go")
                }
            }
            fills = session.leftRecovery to session.rightRecovery

            // The card on the lock screen says the same.
            val live = card.shown!!
            if (phase !is RunnerPhase.Idle) {
                assertEquals(when {
                    phase.isPaused -> SessionActivityPhase.paused
                    running is RunnerPhase.LeadIn -> SessionActivityPhase.leadIn
                    switching -> SessionActivityPhase.switching
                    running is RunnerPhase.Resting -> SessionActivityPhase.resting
                    running is RunnerPhase.Releasing -> SessionActivityPhase.releasing
                    running is RunnerPhase.Armed -> SessionActivityPhase.armed
                    else -> SessionActivityPhase.pulling
                }, live.phase, at)
                assertEquals(listOf(slot.side, slot.grip, slot.setIndex + 1, number, perSide),
                    listOf(live.side, live.grip, live.setNumber, live.repPosition, live.repTotal), at)
            }
        }
    }
}
