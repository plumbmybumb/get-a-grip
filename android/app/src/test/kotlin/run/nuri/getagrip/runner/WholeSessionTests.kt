// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.runner

import run.nuri.getagrip.FakeClock
import run.nuri.getagrip.RecordingProgressorClient
import run.nuri.getagrip.ble.PacketBoundary
import run.nuri.getagrip.ble.ProgressorConnectionState
import run.nuri.getagrip.ble.StreamStartCause
import run.nuri.getagrip.data.CriticalForceRecordEntity
import run.nuri.getagrip.data.MaxRecordEntity
import run.nuri.getagrip.data.SessionTemplateEntity
import run.nuri.getagrip.data.WorkoutLogEntity
import run.nuri.getagrip.data.criticalForceTable
import run.nuri.getagrip.engine.AnalysisExport
import run.nuri.getagrip.engine.BackgroundPausePolicy
import run.nuri.getagrip.engine.CriticalForceProtocol
import run.nuri.getagrip.engine.CriticalForceResult
import run.nuri.getagrip.engine.CriticalForceTable
import run.nuri.getagrip.engine.DayStamp
import run.nuri.getagrip.engine.FingerSet
import run.nuri.getagrip.engine.ForceSample
import run.nuri.getagrip.engine.GaugeKind
import run.nuri.getagrip.engine.GripPosition
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.HandMode
import run.nuri.getagrip.engine.MaxSource
import run.nuri.getagrip.engine.MaxTable
import run.nuri.getagrip.engine.PlanMath
import run.nuri.getagrip.engine.ProgressorEvent
import run.nuri.getagrip.engine.RepInSet
import run.nuri.getagrip.engine.RepOutcome
import run.nuri.getagrip.engine.RoutineDraft
import run.nuri.getagrip.engine.RoutineShare
import run.nuri.getagrip.engine.RoutineSummary
import run.nuri.getagrip.engine.RunnerCue
import run.nuri.getagrip.engine.RunnerEvent
import run.nuri.getagrip.engine.RunnerPhase
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SessionRunner
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.engine.TargetBandGate
import run.nuri.getagrip.engine.TargetBasis
import run.nuri.getagrip.engine.TrainingLoad
import run.nuri.getagrip.inertScope
import run.nuri.getagrip.store.AnalysisExportAssembler
import run.nuri.getagrip.store.DeviceStore
import run.nuri.getagrip.ui.history.SessionDetailContent
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/// Somebody trains a whole routine through the app's own session: packets from the gauge, the
/// ten-a-second clock, and a hand that only does what the screen asks. The script keeps its own
/// account of the routine and of every reading, and what the app shows on the way and saves at
/// the end is held against that, never against the engine.
class WholeSessionTests {

    // MARK: - The person

    /// One pull the routine asks for, worked out here from the routine's own words.
    private data class Asked(val set: Int, val number: Int, val of: Int, val side: Side, val grip: GripSpec, val hold: Int)

    private class Beat(
        val time: Double, val snapshot: RunnerSnapshot, val card: Card,
        val fraction: Double?, val left: Float, val right: Float,
    )

    /// What the notification holds, and the seconds its clock had when it was posted.
    private class Card(val state: SessionActivityState, val content: LiveUpdateContent, val remaining: Double?, var time: Double)

    private class Reading(val micros: Long, val kg: Double)
    private class Done(val held: Double, val peak: Double, val average: Double)

    private class Climber(
        val plan: SessionPlan, val kind: GaugeKind = GaugeKind.progressor, val timerOnly: Boolean = false,
        maxes: MaxTable = MaxTable(), criticalForces: CriticalForceTable = CriticalForceTable(),
    ) {
        val clock = FakeClock()
        val client = RecordingProgressorClient(kind)
        val device = DeviceStore(client, scope = inertScope(), clock = clock)
        /// Script time, 100 ms a beat.
        var time = 0.0
        var card: Card? = null
        val beats = mutableListOf<Beat>()
        val cues = mutableListOf<Pair<Double, RunnerCue>>()
        val readings = mutableListOf<Reading>()
        val skippedAt = mutableSetOf<Int>()
        var skippedSetAt = Int.MAX_VALUE
            private set
        var load: (RunnerSnapshot) -> Double = { 20.0 }
        /// Beats between LET GO and the hand leaving the edge.
        var letGoBeats = 0
        private var letGoWait = 0
        /// Whether this beat brings a packet: a broadcast scale has holes.
        var hears: (Int) -> Boolean = { true }
        private var beatCount = 0
        private var micros = 4_294_000_000L // The gauge's counter wraps in the first minute.

        private val publisher = object : ActivityPublisher {
            override var isRunning = false
            private var planned = 0
            private var sets = 0
            override fun start(routineName: String, plannedReps: Int, setCount: Int, state: SessionActivityState) {
                isRunning = true
                planned = plannedReps
                sets = setCount
                update(state)
            }
            override fun update(state: SessionActivityState) {
                val now = System.currentTimeMillis()
                val content = LiveUpdateContent.of(state, planned, sets, now)
                card = Card(state, content, content.chronometerEndsAtMillis?.let { (it - now) / 1_000.0 }, time)
            }
            override fun end() { isRunning = false }
        }

        val session = RunnerSession(
            plan = plan, routineName = "Whole session", device = device, maxes = maxes,
            criticalForces = criticalForces, timerOnly = timerOnly,
            scope = inertScope(), clock = clock, activity = publisher,
            cues = CueSink { cue -> cues += time to cue },
        )

        init {
            client.setState(ProgressorConnectionState.Connected)
            session.begin()
            note()
        }

        private val hand: Double
            get() = when (session.snapshot.phase) {
                is RunnerPhase.Armed, is RunnerPhase.Working -> {
                    letGoWait = letGoBeats
                    load(session.snapshot)
                }
                is RunnerPhase.Releasing -> {
                    letGoWait -= 1
                    if (letGoWait >= 0) load(session.snapshot) else 0.1
                }
                else -> 0.1
            }

        /// A tenth of a second: what the gauge sends, then the clock.
        fun beat() {
            time += 0.1
            clock.uptime += 0.1
            clock.wall += 0.1
            beatCount += 1
            val kg = hand
            micros += 100_000
            if (!timerOnly && client.state.isConnected && hears(beatCount)) packet(kg)
            if (!session.isFinished) session.tickNow()
            note()
        }

        private fun packet(kg: Double) {
            client.onPacketBoundary?.invoke(PacketBoundary.Began(clock.uptime))
            // The Progressor sends eight readings at its own 80 Hz; a scale without a clock one.
            val count = if (kind == GaugeKind.progressor) 8 else 1
            for (index in 0 until count) {
                val at = micros - 100_000 + (index + 1) * (if (count == 8) 12_500L else 100_000L)
                val reading = if (kg > 1) kg + 0.4 * sin(at / 90_000.0) else kg
                readings += Reading(at, reading)
                client.emit(ProgressorEvent.Sample(ForceSample(reading, at.toUInt(), isBatchStart = index == 0)))
            }
            client.onPacketBoundary?.invoke(PacketBoundary.Ended)
        }

        fun note() {
            beats += Beat(time, session.snapshot, card!!, session.phaseRemainingFraction,
                session.leftRecovery, session.rightRecovery)
        }

        // What the runner screen does.

        fun dropLink() { client.setState(ProgressorConnectionState.Disconnected(reason = null)); note() }

        /// Back on a fresh device clock, as the Progressor comes back.
        fun restoreLink() { micros = 40_000; client.setState(ProgressorConnectionState.Connected); note() }

        /// Zero, as the button does it. A Progressor that takes it starts its clock again.
        fun zero() {
            val sent = client.commands.size
            session.tare()
            if (client.commands.size > sent) micros = 40_000
            note()
        }

        fun act(event: RunnerEvent) {
            if (event == RunnerEvent.SkipRep || event == RunnerEvent.SkipSet) skippedAt += beats.size
            if (event == RunnerEvent.SkipSet) skippedSetAt = beats.size
            session.send(event)
            note()
        }

        fun leaveTheApp() {
            session.send(RunnerEvent.StreamRestarted)
            if (BackgroundPausePolicy.pausesOnLeavingForeground(isBackground = true,
                    isConnected = client.state.isConnected,
                    sustainsBackgroundStreaming = kind.capabilities.sustainsBackgroundStreaming)) session.send(RunnerEvent.Pause)
            note()
        }

        fun comeBack() {
            device.dropStaleTrace()
            session.startIfReady(StreamStartCause.foreground)
            micros = 70_000
            if (session.snapshot.phase.isPaused) session.send(RunnerEvent.Resume)
            note()
        }

        fun run(limit: Double = 7_200.0, until: (RunnerSnapshot) -> Boolean = { false }) {
            val stop = time + limit
            while (!session.isFinished && time < stop && !until(session.snapshot)) beat()
        }
    }

    /// The routine read aloud, the way the builder describes it.
    private fun asked(plan: SessionPlan): List<Asked> {
        val first = plan.startingHand
        val second = if (first == Side.left) Side.right else Side.left
        return plan.sets.filter { it.repsPerSide > 0 }.flatMapIndexed { index, set ->
            val hold = set.holdSeconds ?: plan.holdSeconds
            fun pull(number: Int, side: Side) = Asked(index + 1, number, set.repsPerSide, side, set.grip, hold)
            val numbers = 1..set.repsPerSide
            when (plan.handMode) {
                HandMode.bothHands -> numbers.map { pull(it, Side.both) }
                HandMode.alternateEachSet -> numbers.map { pull(it, first) } + numbers.map { pull(it, second) }
                else -> numbers.flatMap { listOf(pull(it, first), pull(it, second)) }
            }
        }
    }

    /// What the hand did, one entry per time it took the edge: the first tenth of a second
    /// starts the hold, then the hold runs for its seconds. Read off the readings alone.
    private fun done(readings: List<Reading>, holds: List<Int>, over: Double, firstReadingStarts: Boolean, cap: Long): List<Done> {
        val out = mutableListOf<Done>()
        var index = 0
        while (index < readings.size && out.size < holds.size) {
            if (readings[index].kg < over) { index++; continue }
            val on = readings[index].micros
            if (!firstReadingStarts) while (index < readings.size && readings[index].micros - on < 100_000) index++
            if (index >= readings.size) break
            var peak = readings[index].kg
            var held = 0L
            var weighted = 0.0
            val target = holds[out.size] * 1_000_000L
            index++
            while (index < readings.size && held < target && readings[index].kg >= over) {
                val gap = minOf(cap, readings[index].micros - readings[index - 1].micros)
                held += gap
                weighted += gap * readings[index].kg
                peak = maxOf(peak, readings[index].kg)
                index++
            }
            out += Done(held / 1e6, peak, if (held > 0) weighted / held else 0.0)
            while (index < readings.size && readings[index].kg >= over) index++
        }
        return out
    }

    // MARK: - The checks every session gets

    private fun close(expected: Double, actual: Double, by: Double, at: String) =
        assertTrue(abs(expected - actual) <= by, "$at: expected $expected, was $actual")

    /// The phone, and the notification at the same moment, for every beat.
    private fun checkEveryBeat(climber: Climber, name: String = "") {
        val asked = asked(climber.plan)
        var last: Pair<Int, Double>? = null
        climber.beats.forEachIndexed { number, beat ->
            val shown = beat.snapshot
            if (shown.isFinished) return@forEachIndexed
            val at = "$name ${climber.plan.handMode} at ${"%.1f".format(beat.time)} s, ${shown.phase}"
            // Which pull the screen is about: the one behind you only until you let go.
            var index = shown.completedRepCount
            val running = (shown.phase as? RunnerPhase.Paused)?.before ?: shown.phase
            if (running is RunnerPhase.Releasing) index -= 1
            val want = asked[index]
            assertEquals(want.set, shown.setNumber, at)
            assertEquals(asked.last().set, shown.setCount, at)
            assertEquals(RepInSet(want.number, want.of), shown.rep, at)
            assertEquals(want.side, shown.side, at)
            assertEquals(want.grip, shown.grip, at)

            val state = beat.card.state
            assertEquals(want.number, state.repPosition, at)
            assertEquals(want.of, state.repTotal, at)
            assertEquals(want.set, state.setNumber, at)
            assertEquals(want.side, state.side, at)
            assertEquals(want.grip, state.grip, at)
            assertEquals(shown.targetBand?.start, state.targetLoKg, at)
            // The notification's own clock, run on from the post to now, against the phone's numeral.
            val remaining = beat.card.remaining
            if (remaining != null) {
                val left = remaining - (beat.time - beat.card.time)
                assertTrue(left > shown.secondsShown - 1.3 && left < shown.secondsShown + 0.3,
                    "$at: the card says $left, the phone ${shown.secondsShown}")
            } else {
                assertFalse(shown.phase.isCountingDown, at)
            }
            // A clock standing still says its seconds in the title, or nothing.
            Regex("· (\\d+)s").find(beat.card.content.title)?.let {
                assertEquals(shown.secondsShown, it.groupValues[1].toInt(), at)
            }
            if (shown.phase is RunnerPhase.Working && remaining == null) {
                assertTrue(beat.card.content.title.contains("· "), "$at: no clock and no seconds")
            }
            // A countdown's bar only drains.
            val fraction = beat.fraction
            if (shown.phase.isCountingDown && fraction != null) {
                last?.let { if (it.first == shown.clockIdentity) assertTrue(fraction <= it.second + 1e-9, at) }
                last = shown.clockIdentity to fraction
            }
            checkHands(beat, climber.beats.getOrNull(number - 1), number in climber.skippedAt,
                owed = number < climber.skippedSetAt, climber.plan, at)
        }
    }

    private fun checkHands(beat: Beat, last: Beat?, skipped: Boolean, owed: Boolean, plan: SessionPlan, at: String) {
        val shown = beat.snapshot
        if (shown.phase is RunnerPhase.Releasing) assertEquals(0, shown.secondsShown, at)
        for (side in listOf(Side.left, Side.right)) {
            fun fill(of: Beat) = if (side == Side.left) of.left else of.right
            val fill = fill(beat)
            if (plan.handMode != HandMode.alternateRounds) { assertEquals(1f, fill, at); continue }
            when (shown.phase) {
                is RunnerPhase.Working -> if (shown.side == side) assertEquals(1f, fill, at)
                is RunnerPhase.Releasing -> if (shown.handOnEdge == side) assertEquals(1f, fill, at)
                // Rested, or within half a second of it. Skip set owes no rest.
                is RunnerPhase.Armed -> if (shown.side == side && owed)
                    assertTrue(fill > 1 - 0.55 / maxOf(1, plan.restSeconds), at)
                else -> Unit
            }
            assertTrue(fill in 0f..1f, at)
            if (last == null || skipped) continue
            val before = fill(last)
            // It empties when its own pull ends, and at no other time.
            val was = (last.snapshot.phase as? RunnerPhase.Paused)?.before ?: last.snapshot.phase
            val wasOn = when (was) {
                is RunnerPhase.Working -> last.snapshot.side == side
                is RunnerPhase.Releasing -> last.snapshot.handOnEdge == side
                else -> false
            }
            if (!wasOn) assertTrue(fill >= before, "$side $at: $before, then $fill")
            if (shown.phase == last.snapshot.phase && shown.phase.isPaused) assertEquals(before, fill, "$side $at")
            // Waiting for the load stops the hold's clock, never the rest of the hand that is off.
            if (shown.phase == last.snapshot.phase && shown.holdClockIsStopped && last.snapshot.holdClockIsStopped) {
                if (shown.side == side) assertEquals(before, fill, "$side $at")
                else if (before in 0.001f..0.99f) assertTrue(fill > before, "$side $at: $before, then $fill")
            }
        }
    }

    /// The finish screen's four numbers, the left and right card, History's detail and both CSV
    /// files, against what the script did.
    private fun checkWhatIsKept(climber: Climber, seconds: Double? = null) {
        val asked = asked(climber.plan)
        val reps = climber.session.runner.results
        val measured = !climber.timerOnly
        assertEquals(asked.size, reps.size)
        val holds = asked.map { it.hold }
        val caps = climber.kind.capabilities
        val truth = if (measured) done(climber.readings, holds, climber.plan.thresholdKg, caps.isBroadcast,
            if (caps.hasDeviceClock) Long.MAX_VALUE else 1_000_000L) else holds.map { Done(it.toDouble(), 0.0, 0.0) }
        assertEquals(asked.size, truth.size)
        reps.forEachIndexed { index, rep ->
            val want = asked[index]
            val at = "${climber.plan.handMode} pull ${index + 1}"
            assertEquals(want.set - 1, rep.setIndex, at)
            assertEquals(want.side, rep.side, at)
            assertEquals(want.grip, rep.grip, at)
            assertEquals(want.hold, rep.targetSeconds, at)
            assertEquals(RepOutcome.completed, rep.outcome, at)
            close(truth[index].held, rep.heldSeconds, if (measured) 0.0126 else 0.11, at)
            close(truth[index].peak, rep.peakKg, 0.0001, at)
            close(truth[index].average, rep.avgKg, 0.02, at)
        }
        // Every hold and every gap ends on the first beat after its time.
        seconds?.let { close(it, climber.time, 0.11 * 2 * asked.size, "${climber.plan.handMode}") }
        checkSaved(climber)
    }

    private fun log(climber: Climber): WorkoutLogEntity {
        val outcome = climber.session.outcome()
        return WorkoutLogEntity.from(outcome.plan, null, outcome.routineName, 2, outcome.results,
            outcome.startedAt, outcome.finishedAt, DayStamp.today())
    }

    private fun csv(log: WorkoutLogEntity, detail: AnalysisExport.CSVDetail, maxes: List<MaxRecordEntity> = emptyList(),
                    tests: List<CriticalForceRecordEntity> = emptyList()): List<Map<String, String>> {
        val input = AnalysisExportAssembler.input(listOf(log), maxes, tests, criticalForceLookupOnly = true, reps = { it.reps },
            displayName = { it.templateName }, today = DayStamp.today())
        val lines = AnalysisExport.csv(input, AnalysisExport.CSVScope.workout, detail).text.split("\r\n").filter { it.isNotEmpty() }
        val headers = lines[0].split(",")
        return lines.drop(2).map { headers.zip(it.split(",")).toMap() }
    }

    /// Saved the way the finish screen saves it, then read back everywhere it is shown.
    private fun checkSaved(climber: Climber, at: String = "") {
        val asked = asked(climber.plan)
        val outcome = climber.session.outcome()
        val reps = climber.session.runner.results
        val log = log(climber)
        close(climber.time, java.time.Duration.between(log.startedAt, log.finishedAt).toMillis() / 1_000.0, 0.11, "$at duration")

        val held = reps.sumOf { it.heldSeconds }
        val peak = reps.maxOfOrNull { it.peakKg } ?: 0.0
        val completed = reps.count { it.outcome == RepOutcome.completed }
        val detail = SessionDetailContent.of(log, log.templateName, log.reps, emptyList())
        assertEquals(reps, detail.reps, "What was pulled is what is read back")
        for ((finish, history) in listOf(outcome.completedReps to detail.completedReps, completed to detail.completedReps,
            outcome.plannedReps to detail.plannedReps, asked.size to detail.plannedReps,
            detail.setSizes.sum() to asked.size)) assertEquals(finish, history, at)
        close(held, outcome.totalHeldSeconds, 1e-9, at)
        assertEquals(Math.round(held).toInt(), detail.heldSeconds, at)
        assertEquals(peak, outcome.peakKg, at)
        assertEquals(peak, detail.peakKg, at)
        close(outcome.avgKg, detail.avgKg, 1e-9, at)
        assertEquals(!climber.timerOnly && peak > 0, detail.measured, at)

        val both = reps.filter { it.heldSeconds > 0 }.map { it.side }.toSet().containsAll(listOf(Side.left, Side.right))
        assertEquals(both, detail.hands != null, at)
        detail.hands?.let { hands ->
            assertEquals(TrainingLoad.handTotals(reps), hands)
            assertEquals(completed, hands.left.pulls + hands.right.pulls, at)
            close(held, hands.left.seconds + hands.right.seconds, 1e-6, at)
            assertEquals(peak, maxOf(hands.left.peakKg ?: 0.0, hands.right.peakKg ?: 0.0), at)
            assertEquals(!detail.measured, hands.left.avgKg == null, at)
        }

        for (table in AnalysisExport.CSVDetail.entries) {
            val rows = csv(log, table)
            val workout = rows.first { it["record"] == "workout" }
            assertEquals("$completed", workout["completed"], at)
            assertEquals("${asked.size}", workout["planned"], at)
            close(held, workout.getValue("held_s").toDouble(), 0.051, at)
            assertEquals(if (detail.measured) "%.1f".format(peak) else "", workout["peak_kg"], at)
            val parts = rows.filter { it["record"] == if (table == AnalysisExport.CSVDetail.pulls) "pull" else "set" }
            close(held, parts.sumOf { it.getValue("held_s").toDouble() }, 0.051 * maxOf(1, parts.size), at)
            for (side in listOf(Side.left, Side.right)) {
                val hand = (if (side == Side.left) detail.hands?.left else detail.hands?.right) ?: continue
                val own = parts.filter { it["hand"] == side.rawValue }
                close(hand.seconds, own.sumOf { it.getValue("held_s").toDouble() }, 0.051 * own.size, "$at $table $side")
                assertEquals(hand.pulls, if (table == AnalysisExport.CSVDetail.pulls) own.count { it["outcome"] == "completed" }
                    else own.sumOf { it["completed"]?.toIntOrNull() ?: 0 }, "$at $table $side")
            }
        }
    }

    // MARK: - Every kind of session, start to finish

    private fun routine(mode: HandMode, perSide: Int = 3, hold: Int = 3, rest: Int = 8, pause: Int = 12,
                        leadIn: Int = 0, first: Side = Side.left) = SessionPlan(
        name = "Whole session", handMode = mode, startingHand = first, holdSeconds = hold, restSeconds = rest,
        setBreakSeconds = pause, leadInSeconds = leadIn,
        sets = listOf(SetPlan(grip = GripSpec(), repsPerSide = perSide),
            SetPlan(grip = GripSpec(edgeMM = 15, fingers = FingerSet.frontTwo), repsPerSide = perSide - 1),
            SetPlan(grip = GripSpec(fingers = FingerSet.frontTwo, position = GripPosition.pinch), repsPerSide = 1, holdSeconds = 2)),
    )

    @Test fun everyKindOfRoutineIsShownAndKeptAsItWasPulled() {
        for (mode in HandMode.entries) for (leadIn in listOf(0, 5)) for (first in listOf(Side.left, Side.right)) {
            val climber = Climber(routine(mode, leadIn = leadIn, first = first))
            climber.load = { if (it.side == Side.right) 18.0 else 21.0 }
            climber.letGoBeats = 4
            climber.run()
            checkEveryBeat(climber)
            checkWhatIsKept(climber)
        }
    }

    @Test fun withoutAGaugeTheClockAloneIsShownAndKept() {
        for (mode in HandMode.entries) for (leadIn in listOf(0, 5)) {
            val plan = routine(mode, leadIn = leadIn)
            val climber = Climber(plan, timerOnly = true)
            climber.run()
            checkEveryBeat(climber)
            checkWhatIsKept(climber, seconds = PlanMath.totalSeconds(plan, timerOnly = true).toDouble())
        }
    }

    // MARK: - The numbers the routine promises

    private fun morning(sets: Int = 2) = SessionPlan(
        name = "Whole session", handMode = HandMode.alternateRounds, holdSeconds = 10, restSeconds = 20,
        setBreakSeconds = 60, leadInSeconds = 5, sets = List(sets) { SetPlan(grip = GripSpec(), repsPerSide = 6) })

    private data class Ran(val set: Int, val side: Side, val start: Double, val end: Double)

    /// When each pull ran, from the beats alone.
    private fun pullTimes(climber: Climber): List<Ran> {
        val out = mutableListOf<Ran>()
        var on: Pair<Int, Ran>? = null
        for (beat in climber.beats) {
            val slot = (beat.snapshot.phase as? RunnerPhase.Working)?.slot
            if (on != null && on.first != slot) { out += on.second.copy(end = beat.time); on = null }
            if (slot != null && on == null) on = slot to Ran(beat.snapshot.setNumber!!, beat.snapshot.side!!, beat.time, 0.0)
        }
        return out
    }

    /// 20 s of rest for each hand and 170 s a set, the other hand's pull being half of the rest.
    /// Without a gauge the hands get 5 s to swap, which leaves 5 s to wait: the same 20.
    @Test fun tenOnTwentyOffSixPerSideTakesWhatItSays() {
        for (timerOnly in listOf(true, false)) {
            val climber = Climber(morning(), timerOnly = timerOnly)
            climber.run()
            checkEveryBeat(climber)
            checkWhatIsKept(climber)
            val pulls = pullTimes(climber)
            assertEquals(24, pulls.size)
            // A hand on a gauge takes a beat to be believed, and lets go on the next one.
            val slack = if (timerOnly) 0.11 else 0.35
            val switch = if (timerOnly) 5 else 0
            val wait = if (timerOnly) 5 else 10
            val setLength = if (timerOnly) 175 else 170
            for (set in 1..2) {
                val own = pulls.filter { it.set == set }
                close(setLength.toDouble(), own.last().end - own.first().start, if (timerOnly) 2.5 else 4.0, "set $set")
                for (side in listOf(Side.left, Side.right)) {
                    val hand = own.filter { it.side == side }
                    assertEquals(6, hand.size)
                    hand.zipWithNext { one, next -> close(20.0, next.start - one.end, slack * 3, "$side rests") }
                }
            }
            // The break and its lead-in are two clocks, each read every tenth of a second.
            close(60.0, pulls[12].start - pulls[11].end, slack * 2, "the break")
            // Rep 1/6 to 6/6, twice each, on the phone and on the card.
            val seen = mutableListOf<String>()
            for (beat in climber.beats) {
                if (beat.snapshot.phase !is RunnerPhase.Working) continue
                val rep = beat.snapshot.rep!!
                val text = "${beat.snapshot.setNumber} ${rep.number}/${rep.count} ${beat.snapshot.side}"
                if (seen.lastOrNull() != text) seen += text
                assertEquals("Set ${beat.snapshot.setNumber} of 2 · Rep ${rep.number} of 6", beat.card.content.subText)
            }
            assertEquals((1..2).flatMap { set -> (1..6).flatMap { listOf("$set $it/6 left", "$set $it/6 right") } }, seen)
            assertEquals(5 + setLength + 60 + setLength, PlanMath.totalSeconds(climber.plan, timerOnly))
            if (timerOnly) close(415.0, climber.time, 5.0, "the session")

            // The file's own clock: what was asked between two pulls, and what went by.
            val rows = csv(log(climber), AnalysisExport.CSVDetail.pulls).filter { it["record"] == "pull" }
            assertEquals(listOf(60, 0).flatMap { last -> List(6) { listOf(switch, wait) }.flatten().dropLast(1) + last }.map { "$it" },
                rows.map { it["planned_rest_s"] })
            assertEquals(List(24) { if (it % 12 == 0) "5" else "0" }, rows.map { it["planned_lead_in_s"] })
            rows.forEachIndexed { index, row ->
                close(pulls[index].start, row.getValue("started_elapsed_s").toDouble(), 0.16, "pull ${index + 1}")
                close(pulls[index].end, row.getValue("ended_elapsed_s").toDouble(), 0.16, "pull ${index + 1}")
                if (index > 0) close(if (index == 12) 60.0 else (if (index % 2 == 1) switch else wait).toDouble(),
                    row.getValue("gap_before_s").toDouble(), slack * 2 + 0.1, "before pull ${index + 1}")
            }

            // One countdown over the whole break: 60 to 0, and a bar that never jumps.
            val pause = climber.beats.filter { it.time > pulls[11].end - 0.01 && it.time < pulls[12].start - 0.15 }
            pause.zipWithNext { one, next ->
                if (one.snapshot.phase.isCountingDown && next.snapshot.phase.isCountingDown) {
                    assertTrue(one.snapshot.secondsShown - next.snapshot.secondsShown in 0..1, "${one.time}")
                    // It may stand still for the beat between the two clocks.
                    val step = (one.fraction ?: 0.0) - (next.fraction ?: 0.0)
                    assertTrue(step > -1e-9 && step < 0.1 / 60 + 0.0005, "bar at ${one.time}: $step")
                    assertEquals(one.snapshot.clockIdentity, next.snapshot.clockIdentity)
                }
            }
            assertEquals(60, pause.first { it.snapshot.phase.isCountingDown }.snapshot.secondsShown)
            fun beeps(from: Double, to: Double) = climber.cues.filter { it.first > from - 0.01 && it.first < to }.mapNotNull { (_, cue) ->
                when (cue) {
                    is RunnerCue.RestTick -> cue.secondsRemaining
                    is RunnerCue.LeadInTick -> cue.secondsRemaining
                    else -> null
                }?.takeIf { it in 1..3 }
            }
            for (pull in if (timerOnly) listOf(12, 1, 2, 3) else listOf(12, 2, 4)) assertEquals(listOf(3, 2, 1), beeps(pulls[pull - 1].end, pulls[pull].start), "before pull ${pull + 1}")
        }
    }

    /// Any routine at all, on whole seconds: what its card, the builder's title, the overview and
    /// a phone it is shared with say it takes is when it ends, but for the seconds a session
    /// without a gauge adds to change hands.
    @Test fun everyRoutineTakesTheTimeItSaysItTakes() {
        val random = Random(20_261_222)
        repeat(400) {
            val plan = SessionPlan(
                name = "Whole session", handMode = HandMode.entries.random(random),
                startingHand = if (random.nextBoolean()) Side.left else Side.right,
                holdSeconds = random.nextInt(3, 13), restSeconds = listOf(0, 3, 5, 6, 20).random(random),
                setBreakSeconds = listOf(0, 4, 30, 60).random(random), leadInSeconds = listOf(0, 3, 5, 10).random(random),
                waitForReleaseBeforeRest = random.nextBoolean(),
                sets = List(random.nextInt(1, 5)) {
                    SetPlan(repsPerSide = random.nextInt(0, 7), holdSeconds = if (random.nextBoolean()) 7 else null,
                        restSeconds = if (random.nextBoolean()) 9 else null)
                },
            )
            if (PlanMath.totalReps(plan) == 0) return@repeat
            val runner = SessionRunner(plan, timerOnly = true)
            runner.handle(RunnerEvent.Start, 0.0)
            var second = 0
            while (!runner.isFinished && second < 10_000) {
                second += 1
                runner.handle(RunnerEvent.Tick, second.toDouble())
            }
            val draft = RoutineDraft.blank().copy(plan = plan)
            val shared = RoutineShare.draft(assertNotNull(RoutineShare.url(draft)))
            val card = RoutineSummary.previewing(draft)
            assertEquals(second, PlanMath.totalSeconds(plan, timerOnly = true), "$plan")
            val live = plan.executable
            // With a gauge the hands need no 5 s to swap, so a card says less.
            val perHand = plan.handMode == HandMode.alternateRounds
            val said = if (perHand) PlanMath.totalSeconds(plan) else second
            assertTrue(said <= second)
            assertEquals(said, card.estimatedSeconds, "$plan")
            assertEquals(said, RoutineSummary.previewing(shared).estimatedSeconds)
            assertEquals(said, SessionTemplateEntity.from(draft, sortIndex = 0).estimatedSeconds)
            assertEquals(card.totalReps, runner.results.size)
            assertTrue(card.metaLine.endsWith(PlanMath.approxMinutes(said)), card.metaLine)
            // Set by set, as a row and the overview say it, with the breaks between them.
            val rows = live.sets.sumOf { PlanMath.setSeconds(it, live) } + (live.sets.size - 1) * PlanMath.breakRest(live)
            // A hand's rest may run on into the next set, which no row can say.
            if (perHand) assertTrue(rows <= said, "$plan") else assertEquals(said, rows)
        }
    }

    /// A hand's fill is a straight line from the end of its pull over the rest that was typed,
    /// whatever the other hand does, and after its last pull too.
    @Test fun aHandFillsInAStraightLineOverItsOwnRest() {
        for ((leadIn, first) in listOf(0 to Side.left, 5 to Side.right)) {
            val climber = Climber(routine(HandMode.alternateRounds, perSide = 3, hold = 4, rest = 12, pause = 20,
                leadIn = leadIn, first = first), timerOnly = true)
            climber.run()
            val pulls = pullTimes(climber)
            for (beat in climber.beats) {
                if (beat.snapshot.isFinished) continue
                for (side in listOf(Side.left, Side.right)) {
                    val own = pulls.filter { it.side == side }
                    val fill = (if (side == Side.left) beat.left else beat.right).toDouble()
                    val pulling = own.any { beat.time > it.start - 0.001 && beat.time < it.end - 0.001 }
                    val last = own.lastOrNull { it.end <= beat.time + 0.001 }
                    val line = if (last == null || pulling) 1.0 else minOf(1.0, (beat.time - last.end) / 12)
                    close(line, fill, 0.02, "$side at ${beat.time}")
                }
            }
        }
    }

    // MARK: - When something goes wrong

    /// Every place a session can be, with a hand that takes its time over LET GO.
    private val places: List<Pair<String, (RunnerSnapshot) -> Boolean>> = listOf(
        "ready" to { it.phase == RunnerPhase.LeadIn(0) },
        "armed" to { it.phase == RunnerPhase.Armed(2) },
        "working" to { it.phase == RunnerPhase.Working(2) && it.secondsShown == 2 },
        "let go before the other hand" to { it.phase == RunnerPhase.Releasing(2) },
        "the other hand's turn" to { it.phase == RunnerPhase.Armed(3) },
        "let go before a rest" to { it.phase == RunnerPhase.Releasing(3) },
        "rest" to { it.phase == RunnerPhase.Resting(3) && it.secondsShown == 4 },
        "last let go of the set" to { it.phase == RunnerPhase.Releasing(5) },
        "set break" to { it.isSetBreak && it.secondsShown == 9 },
        "break's ready" to { it.isBreakLeadIn && it.secondsShown == 3 },
        "last pull" to { it.phase == RunnerPhase.Working(11) },
    )

    /// Each pull at a load of its own, so a reading kept with the wrong pull shows.
    private fun weighed(plan: SessionPlan) = Climber(plan).apply {
        letGoBeats = 6
        load = { shown -> 12.0 + shown.completedRepCount - if (shown.phase is RunnerPhase.Releasing) 1 else 0 }
    }

    private fun checkLoads(climber: Climber, at: String) {
        climber.session.runner.results.forEachIndexed { index, rep ->
            if (rep.heldSeconds <= 0) return@forEachIndexed
            // A pull cut off in its first moments has not met the whole wobble yet.
            val whole = rep.outcome == RepOutcome.completed
            close(12.0 + index, rep.avgKg, if (whole) 0.25 else 0.42, "$at, pull ${index + 1}")
            close((if (whole) 12.4 else 12.0) + index, rep.peakKg, if (whole) 0.05 else 0.42, "$at, pull ${index + 1}")
            if (whole) close(rep.targetSeconds.toDouble(), rep.heldSeconds, 0.0126, "$at, pull ${index + 1}")
        }
    }

    @Test fun nothingIsLostOrMixedWhenTheLinkDropsOrTheSessionPausesAnywhere() {
        val pause: (Climber) -> Unit = { it.act(RunnerEvent.Pause) }
        val resume: (Climber) -> Unit = { it.act(RunnerEvent.Resume) }
        val lose: (Climber) -> Unit = { it.dropLink() }
        val back: (Climber) -> Unit = { it.restoreLink() }
        val troubles = listOf(
            "link lost and back" to listOf(lose, back),
            "pause, resume" to listOf(pause, resume),
            "pause, lost, back, resume" to listOf(pause, lose, back, resume),
            "pause, lost, resume, back" to listOf(pause, lose, resume, back),
            "lost, pause, back, resume" to listOf(lose, pause, back, resume),
            "lost, pause, resume, back" to listOf(lose, pause, resume, back),
            "out of the app and back" to listOf<(Climber) -> Unit>({ it.leaveTheApp() }, { it.comeBack() }),
            "zeroed" to listOf<(Climber) -> Unit>({ it.zero() }),
            "pause, zeroed, resume" to listOf(pause, { it.zero() }, resume),
            "the phone's clock put back an hour, then right" to listOf<(Climber) -> Unit>(
                { it.clock.wall -= 3_600 }, { it.clock.wall += 3_600 }),
        )
        for (mode in listOf(HandMode.alternateRounds, HandMode.alternateEachRep)) for ((place, reached) in places) {
            for ((trouble, steps) in troubles) {
                val at = "$trouble at $place, $mode"
                val climber = weighed(routine(mode, leadIn = 5))
                climber.run(until = reached)
                assertFalse(climber.session.isFinished, "never met $at")
                for (step in steps) { step(climber); repeat(23) { climber.beat() } }
                climber.run()
                assertTrue(climber.session.isFinished, at)
                assertTrue(climber.session.runner.results.all { it.outcome == RepOutcome.completed }, at)
                checkLoads(climber, at)
                checkEveryBeat(climber, at)
            }
        }
    }

    @Test fun aSkippedPullASkippedSetAndAnEarlyEndKeepExactlyWhatWasDone() {
        for (mode in listOf(HandMode.alternateRounds, HandMode.alternateEachRep)) for ((place, reached) in places) {
            for (event in listOf(RunnerEvent.SkipRep, RunnerEvent.SkipSet, RunnerEvent.Abort)) {
                val at = "$event at $place, $mode"
                val climber = weighed(routine(mode, leadIn = 5))
                climber.run(until = reached)
                val asked = asked(climber.plan)
                val next = climber.session.runner.results.size
                val held = if (climber.session.snapshot.phase !is RunnerPhase.Working) 0.0
                    else climber.time - climber.beats.last { it.snapshot.phase !is RunnerPhase.Working }.time
                climber.act(event)
                climber.run()
                assertTrue(climber.session.isFinished, at)
                val ends: Map<Int, RepOutcome> = when (event) {
                    RunnerEvent.SkipRep -> mapOf(next to RepOutcome.skipped)
                    RunnerEvent.SkipSet -> asked.indices.filter { it >= next && asked[it].set == asked[next].set }.associateWith { RepOutcome.skipped }
                    else -> mapOf(next to RepOutcome.aborted)
                }
                val results = climber.session.runner.results
                assertEquals(if (event == RunnerEvent.Abort) next + 1 else asked.size, results.size, at)
                results.forEachIndexed { index, rep -> assertEquals(ends[index] ?: RepOutcome.completed, rep.outcome, "$at, pull ${index + 1}") }
                close(held, results[next].heldSeconds, 0.15, at)
                checkLoads(climber, at)
                checkEveryBeat(climber, at)
                checkSaved(climber, at)
            }
        }
    }

    // MARK: - Other hands, other gauges

    /// In the target, over it for a while, under it for a while, and back.
    @Test fun aWalkThroughTheTargetCountsWhatTheRoutineCounts() {
        for (gate in TargetBandGate.entries) {
            val base = routine(HandMode.alternateRounds, perSide = 2, hold = 4, leadIn = 5)
            val plan = base.copy(sets = base.sets.map { it.copy(targetLoKg = 18.0, targetHiKg = 24.0) }, waitForReleaseBeforeRest = false,
                pausesOutsideTargetBand = gate != TargetBandGate.off, pausesAboveTargetBand = gate != TargetBandGate.below)
            assertEquals(gate, plan.targetBandGate)
            val climber = Climber(plan)
            val beats = mutableMapOf<Int, Int>()
            climber.load = { shown ->
                val slot = (shown.phase as? RunnerPhase.Working)?.slot
                if (slot == null) 20.0 else {
                    beats[slot] = (beats[slot] ?: 0) + 1
                    when (beats.getValue(slot)) { in 6..13 -> 30.0; in 14..19 -> 10.0; else -> 20.0 }
                }
            }
            climber.run()
            checkEveryBeat(climber, "$gate")
            checkSaved(climber, "$gate")
            val reps = climber.session.runner.results
            assertEquals(asked(plan).size, reps.size)
            for (rep in reps) {
                val hold = rep.targetSeconds.toDouble()
                close(hold, rep.heldSeconds, 0.0126, "$gate")
                close(30.4, rep.peakKg, 0.05, "the hardest reading, wherever it was")
                close(when (gate) {
                    TargetBandGate.outside -> 20.0
                    TargetBandGate.below -> (0.8 * 30 + (hold - 0.8) * 20) / hold
                    TargetBandGate.off -> (0.8 * 30 + 0.6 * 10 + (hold - 1.4) * 20) / hold
                }, rep.avgKg, 0.35, "$gate")
            }
        }
    }

    /// A scale that is only heard now and then: one reading at a time, and holes of up to 2.5 s.
    @Test fun aScaleHeardInBurstsKeepsWhatItHeard() {
        for (mode in HandMode.entries) {
            val climber = Climber(routine(mode, hold = 5, rest = 8, leadIn = 5), kind = GaugeKind.whc06)
            climber.hears = { it % 41 !in 7..25 && it % 3 != 0 }
            climber.load = { if (it.side == Side.right) 16.0 else 22.0 }
            climber.run()
            assertTrue(climber.session.isFinished)
            // Seconds on the card run ahead of a clock the radio holds back, so only what is kept.
            checkWhatIsKept(climber)
        }
    }

    @Test fun halfAKiloIsEnoughForARoutineThatSaysSo() {
        for (mode in HandMode.entries) for (rest in listOf(6, 0)) {
            val climber = Climber(routine(mode, rest = rest).copy(thresholdKg = 0.5))
            climber.letGoBeats = 3
            climber.load = { if (it.side == Side.right) 0.8 else 0.96 }
            climber.run()
            assertTrue(climber.session.isFinished, "$mode, rest $rest")
            checkEveryBeat(climber)
            assertTrue(climber.session.runner.results.all { it.outcome == RepOutcome.completed })
            assertEquals(if (mode == HandMode.bothHands) emptySet() else setOf(0.8),
                climber.session.runner.results.filter { it.side == Side.right }.map { it.peakKg }.toSet())
            checkSaved(climber)
        }
    }

    @Test fun anExerciseIsKeptUnderItsNameForEachHand() {
        val wrist = GripSpec(position = GripPosition.exercise("Wrist flexion")!!)
        for (mode in HandMode.entries) {
            val base = routine(mode, leadIn = 5)
            val climber = weighed(base.copy(sets = base.sets.mapIndexed { index, set -> if (index == 1) set.copy(grip = wrist) else set }))
            climber.run()
            checkEveryBeat(climber)
            checkLoads(climber, "$mode")
            checkSaved(climber)
            assertEquals(if (mode == HandMode.bothHands) 2 else 4, climber.session.runner.results.count { it.grip == wrist })
        }
    }

    /// Hands that are not equally strong, a share of whatever is on file for each: the hand's own
    /// number, else the shared one, else nothing. A hand held to the other's lane would never finish.
    @Test fun eachHandIsHeldToAShareOfItsOwnNumberFromTheScreenToTheFile() {
        val shared = GripSpec(edgeMM = 15, fingers = FingerSet.frontTwo)
        val leftOnly = GripSpec(fingers = FingerSet.frontTwo, position = GripPosition.pinch)
        val endurance = GripSpec(edgeMM = 10)
        val before = java.time.Instant.EPOCH
        val maxes = listOf(Triple(GripSpec(), Side.left, 60.0), Triple(GripSpec(), Side.right, 41.0), Triple(shared, Side.both, 70.0),
            Triple(leftOnly, Side.left, 30.0), Triple(endurance, Side.left, 90.0))
            .map { (grip, side, kg) -> MaxRecordEntity.from(grip, kg, MaxSource.measured, side, before) }
        val tests = listOf(Side.left to 24.0, Side.right to 16.0).map { (side, kg) ->
            CriticalForceRecordEntity.from(endurance, side, CriticalForceResult(CriticalForceProtocol.standard, criticalForceKg = kg,
                wPrimeKgS = 100.0, peakKg = 50.0, endForceKg = null, reps = emptyList(), criticalForceReps = 19..24),
                byteArrayOf(), bodyMassKg = null, maxAtTestKg = null, recordedAt = before)
        }
        val table = MaxTable().apply { maxes.forEach { record(it.kg, it.grip.key, it.side) } }

        // By hand, to the half kilo: set, then the lane and the number it is a share of.
        class Share(val lo: Double, val hi: Double, val of: Double, val from: String)
        fun share(set: Int, side: Side): Share? = when {
            set == 1 && side == Side.left -> Share(12.0, 15.0, 60.0, "hand_specific")
            set == 1 && side == Side.right -> Share(8.0, 10.5, 41.0, "hand_specific") // 8.2 and 10.25
            set == 2 -> Share(14.0, 17.5, 70.0, if (side == Side.both) "both_hands" else "both_hands_fallback")
            set == 3 && side == Side.left -> Share(6.0, 7.5, 30.0, "hand_specific")
            set == 4 && side == Side.left -> Share(18.0, 19.0, 24.0, "hand_specific") // 19.2
            set == 4 && side == Side.right -> Share(12.0, 13.0, 16.0, "hand_specific") // 12.8
            else -> null
        }
        for (mode in HandMode.entries) {
            val plan = routine(mode).copy(targetLoPercent = 0.20, targetHiPercent = 0.25, sets = listOf(
                SetPlan(grip = GripSpec(), repsPerSide = 2), SetPlan(grip = shared, repsPerSide = 1),
                SetPlan(grip = leftOnly, repsPerSide = 1),
                SetPlan(grip = endurance, repsPerSide = 1, targetLoPercent = 0.75, targetHiPercent = 0.80,
                    targetBasisRaw = TargetBasis.criticalForce.rawValue)))
            val climber = Climber(plan, maxes = table, criticalForces = tests.criticalForceTable())
            climber.load = { shown -> share(shown.setNumber ?: 0, shown.side ?: Side.both)?.let { (it.lo + it.hi) / 2 } ?: 20.0 }
            climber.run()
            assertTrue(climber.session.isFinished, "$mode")
            checkEveryBeat(climber)
            for (beat in climber.beats) {
                val shown = beat.snapshot
                if (shown.isFinished) continue
                val want = share(shown.setNumber ?: 0, shown.side ?: Side.both)
                assertEquals(want?.lo to want?.hi, shown.targetBand?.start to shown.targetBand?.endInclusive, "$mode at ${beat.time}")
                assertEquals(want?.hi, beat.card.state.targetHiKg, "$mode at ${beat.time}")
            }
            val rows = csv(log(climber), AnalysisExport.CSVDetail.pulls, maxes, tests).filter { it["record"] == "pull" }
            assertEquals(asked(plan).size, rows.size)
            climber.session.runner.results.zip(rows).forEach { (rep, row) ->
                val want = share(rep.setIndex + 1, rep.side)
                val at = "$mode, set ${rep.setIndex + 1}, ${rep.side}"
                fun text(kg: Double?) = kg?.let { "%.1f".format(java.util.Locale.ROOT, it) } ?: ""
                assertEquals(RepOutcome.completed, rep.outcome, at)
                assertEquals(want?.lo to want?.hi, rep.targetBand?.start to rep.targetBand?.endInclusive, at)
                assertEquals(listOf(text(want?.lo), text(want?.hi)), listOf(row["target_low_kg"], row["target_high_kg"]), at)
                val endured = rep.setIndex == 3
                assertEquals(if (endured) "critical_force" else "max", row["target_basis"], at)
                assertEquals(if (endured) listOf("", text(want?.of)) else listOf(text(want?.of), ""),
                    listOf(row["max_at_start_kg"], row["cf_at_start_kg"]), at)
                assertEquals(want?.from ?: if (endured) "no_recorded_cf_at_start" else "no_recorded_max_at_start",
                    row[if (endured) "cf_reference" else "max_reference"], at)
            }
        }
    }

    /// No rest at all between the hands: LET GO comes up, and the other hand starts from nothing.
    @Test fun withNoRestTheOtherHandStartsFromNothing() {
        for (mode in listOf(HandMode.alternateEachRep, HandMode.alternateRounds)) for (waits in listOf(true, false)) {
            val plan = routine(mode, rest = 0, pause = 0).copy(waitForReleaseBeforeRest = waits)
            val climber = weighed(plan)
            climber.run()
            checkEveryBeat(climber)
            checkLoads(climber, "$mode $waits")
            checkSaved(climber)
            val asked = asked(plan)
            assertEquals(asked.indices.toList().dropLast(1).toSet(),
                climber.beats.mapNotNull { (it.snapshot.phase as? RunnerPhase.Releasing)?.slot }.toSet(), "$mode $waits")
            for (slot in asked.indices) {
                val begun = climber.beats.first { it.snapshot.phase == RunnerPhase.Working(slot) }
                assertEquals(asked[slot].hold, begun.snapshot.secondsShown, "$mode, pull ${slot + 1}")
            }
        }
    }

    /// Stopped while the gauge is away, in every place, both ways round.
    @Test fun endingWithTheGaugeAwayKeepsWhatWasHeld() {
        for ((place, reached) in places) for (paused in listOf(false, true)) {
            val climber = weighed(routine(HandMode.alternateRounds, leadIn = 5))
            climber.run(until = reached)
            val next = climber.session.runner.results.size
            climber.dropLink()
            repeat(12) { climber.beat() }
            if (paused) { climber.act(RunnerEvent.Pause); climber.beat() }
            climber.act(RunnerEvent.Abort)
            assertTrue(climber.session.isFinished)
            assertEquals(next, climber.session.runner.results.count { it.outcome == RepOutcome.completed }, place)
            checkLoads(climber, place)
            checkSaved(climber, place)
        }
    }

    @Test fun stoppingAtPullTenOfThirtySixReadsNineOfThirtySix() {
        for (timerOnly in listOf(false, true)) {
            val climber = Climber(morning(sets = 3), timerOnly = timerOnly)
            climber.run { it.phase == RunnerPhase.Working(9) && it.secondsShown == 6 }
            climber.act(RunnerEvent.Abort)
            assertEquals(10, climber.session.runner.results.size)
            checkSaved(climber)
            val log = log(climber)
            val detail = SessionDetailContent.of(log, "", log.reps, emptyList())
            assertEquals("9 of 36", "${detail.completedReps} of ${detail.plannedReps}")
            assertEquals(!timerOnly, detail.measured)
            assertNotNull(detail.hands)
            assertEquals(timerOnly, detail.hands?.left?.peakKg == null)
            if (timerOnly) for (table in AnalysisExport.CSVDetail.entries) for (row in csv(log, table)) {
                assertEquals(listOf("", ""), listOf(row["peak_kg"], row["avg_kg"]))
            }
        }
    }
}
