// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/// **The runner half of the cross-engine contract.**
///
/// A `SessionRunner` is a pure function of the events it is handed, so a whole workout
/// can be written down: every `(t, event, cues)` triple plus the state it ended in.
/// `Fixtures/runner/<scenario>.json` is that recording, and it is asserted from BOTH
/// sides — `RunnerFixtureTests` replays it through this engine, `tools/oracle runner
/// verify` replays it through the real iOS `SessionRunner`. Neither engine can drift
/// without one of those two going red.
///
/// **Recording is opt-in.** By default `theRecordedScenariosMatchTheFixturesOnDisk`
/// re-derives every document and compares it byte for byte with the file, so a Kotlin
/// regression cannot quietly rewrite the evidence against itself. Regenerate on purpose:
///
///     ./android/gradlew :engine:test --tests '*RunnerTrace*' -Dgetagrip.record=1
///
/// Two deliberate departures from `SessionRunnerTests.Feeder`, both to keep the files
/// readable rather than to change what is exercised:
/// - `hold` emits SAMPLES ONLY and `wait` emits TICKS ONLY. A tick outside a countdown
///   phase returns no cues and moves nothing, so the interleaved ticks the XCTest feeder
///   sends during a hold are pure volume here; every countdown a scenario needs is
///   driven by an explicit `wait`.
/// - samples run at 25 Hz, not 80. Any gap under `maxCreditableDeltaMicros` accrues
///   identically, and the scenarios that are ABOUT the gap set it explicitly.
class RunnerTrace(
    val name: String,
    plan: SessionPlan,
    /// `(gripKey, side, kg)`, recorded into the fixture so the oracle rebuilds the same
    /// table — the per-hand loads a rep freezes are part of what is being pinned.
    private val maxes: List<Triple<String, Side, Double>> = emptyList(),
    private val timerOnly: Boolean = false,
    private val maxCreditedSampleGapSeconds: Double? = null,
    private val engagesOnFirstReading: Boolean = false,
) {
    private val authoredPlan = plan
    private val table = MaxTable().also { t ->
        maxes.forEach { t.record(it.third, it.first, it.second) }
    }

    val runner = SessionRunner(
        plan = plan,
        maxes = table,
        timerOnly = timerOnly,
        maxCreditedSampleGapSeconds = maxCreditedSampleGapSeconds,
        engagesOnFirstReading = engagesOnFirstReading,
    )

    private val steps = mutableListOf<JsonObject>()

    var micros: UInt = 0u
    var now: Double = 0.0

    fun send(event: RunnerEvent, at: Double = now): List<RunnerCue> {
        val cues = runner.handle(event, at = at)
        steps.add(
            JsonObject(
                mapOf(
                    "t" to JsonPrimitive(at),
                    "event" to encode(event),
                    "cues" to JsonArray(cues.map { encode(it) }),
                ),
            ),
        )
        return cues
    }

    /// Pin what the runner screen reads after the last step, not only its cues.
    fun show() {
        val last = steps.removeLast()
        steps.add(JsonObject(last + ("shows" to shows(runner, now))))
    }

    fun start() {
        send(RunnerEvent.Start, at = now)
    }

    /// Holds `kg` for `seconds` of device time at 25 Hz.
    fun hold(kg: Double, seconds: Double, hz: Double = 25.0) {
        val period = 1.0 / hz
        val periodMicros = (period * 1_000_000).toUInt()
        val count = kotlin.math.round(seconds * hz).toInt()
        repeat(maxOf(0, count)) {
            micros += periodMicros
            now += period
            send(RunnerEvent.Sample(ForceSample(kg, micros)), at = now)
        }
    }

    /// Come off the edge — what a hand does the moment a hold ends, and what the
    /// release-gated rest is waiting for.
    fun letGo() = hold(kg = 0.2, seconds = 0.2)

    /// Wall-clock only, at 10 Hz. What a rest period actually looks like.
    fun wait(seconds: Double) {
        val count = kotlin.math.round(seconds / 0.1).toInt()
        repeat(maxOf(0, count)) {
            now += 0.1
            send(RunnerEvent.Tick, at = now)
        }
    }

    /// Feed a real Progressor notification, so the recorded samples are the ones the
    /// CODEC produced — batch markers, force filtering and timeline validation included.
    fun deliverPacket(samples: List<Pair<Float, UInt>>) {
        val payload = samples.flatMap { (kg, stamp) ->
            leBytes(kg.toRawBits().toUInt()) + leBytes(stamp)
        }
        val packet = ByteArray(payload.size + 2)
        packet[0] = 0x01
        packet[1] = payload.size.toByte()
        payload.forEachIndexed { i, b -> packet[i + 2] = b.toByte() }
        for (event in ProgressorCodec.decode(packet)) {
            if (event is ProgressorEvent.Sample) send(RunnerEvent.Sample(event.sample), at = now)
        }
    }

    private fun leBytes(v: UInt): List<Int> = listOf(
        (v and 0xFFu).toInt(),
        ((v shr 8) and 0xFFu).toInt(),
        ((v shr 16) and 0xFFu).toInt(),
        ((v shr 24) and 0xFFu).toInt(),
    )

    /// The whole scenario as the document `Fixtures/README.md` describes.
    fun document(): JsonObject {
        val fields = linkedMapOf<String, JsonElement>(
            "name" to JsonPrimitive(name),
            // A STRING of canonical JSON, exactly like `planmath/sequences.json`, so a
            // decode/re-encode round trip on either side is a free byte check.
            "plan" to JsonPrimitive(BlobCodec.encode(authoredPlan)!!),
            "maxes" to JsonArray(
                maxes.map { (grip, side, kg) ->
                    JsonObject(
                        linkedMapOf(
                            "grip" to JsonPrimitive(grip),
                            "side" to JsonPrimitive(side.rawValue),
                            "kg" to JsonPrimitive(kg),
                        ),
                    )
                },
            ),
            "timerOnly" to JsonPrimitive(timerOnly),
            "steps" to JsonArray(steps),
            "final" to JsonObject(
                linkedMapOf(
                    "phase" to JsonPrimitive(phaseText(runner.phase)),
                    "completedRepCount" to JsonPrimitive(runner.completedRepCount),
                    "results" to JsonArray(
                        runner.results.map { JsonPrimitive(BlobCodec.encode(it)!!) },
                    ),
                ),
            ),
        )
        // Optional and omitted when absent, the house rule for every blob: only the
        // synthetic-clock scenarios carry a cap, and the Progressor's answer is "none".
        maxCreditedSampleGapSeconds?.let {
            fields["maxCreditedSampleGapSeconds"] = JsonPrimitive(it)
        }
        // Same rule: only the broadcast scenarios carry it.
        if (engagesOnFirstReading) fields["engagesOnFirstReading"] = JsonPrimitive(true)
        return JsonObject(fields)
    }

    companion object {

        // MARK: - The wire shapes, per Fixtures/README.md

        fun encode(event: RunnerEvent): JsonObject = when (event) {
            RunnerEvent.Start -> typed("start")
            is RunnerEvent.Sample -> JsonObject(
                linkedMapOf(
                    "type" to JsonPrimitive("sample"),
                    "kg" to JsonPrimitive(event.sample.kg),
                    "micros" to JsonPrimitive(event.sample.deviceMicros.toLong()),
                    "batchStart" to JsonPrimitive(event.sample.isBatchStart),
                ),
            )
            RunnerEvent.Tick -> typed("tick")
            RunnerEvent.ConnectionLost -> typed("connectionLost")
            RunnerEvent.ConnectionRestored -> typed("connectionRestored")
            RunnerEvent.TareCommitted -> typed("tareCommitted")
            RunnerEvent.StreamRestarted -> typed("streamRestarted")
            RunnerEvent.Pause -> typed("pause")
            RunnerEvent.Resume -> typed("resume")
            RunnerEvent.SkipRep -> typed("skipRep")
            RunnerEvent.SkipSet -> typed("skipSet")
            RunnerEvent.Abort -> typed("abort")
        }

        fun encode(cue: RunnerCue): JsonObject = when (cue) {
            is RunnerCue.LeadInTick -> typed("leadInTick", "seconds", JsonPrimitive(cue.secondsRemaining))
            is RunnerCue.Armed -> typed("armed", "side", JsonPrimitive(cue.side.rawValue))
            RunnerCue.RepStarted -> typed("repStarted")
            RunnerCue.RepHalfway -> typed("repHalfway")
            is RunnerCue.RepEnded -> typed("repEnded", "completed", JsonPrimitive(cue.completed))
            is RunnerCue.RestTick -> typed("restTick", "seconds", JsonPrimitive(cue.secondsRemaining))
            is RunnerCue.SetCompleted -> typed("setCompleted", "setIndex", JsonPrimitive(cue.setIndex))
            RunnerCue.SessionCompleted -> typed("sessionCompleted")
            RunnerCue.DropoutWarning -> typed("dropoutWarning")
            RunnerCue.ConnectionLost -> typed("connectionLost")
        }

        private fun typed(type: String, key: String? = null, value: JsonElement? = null): JsonObject {
            val fields = linkedMapOf<String, JsonElement>("type" to JsonPrimitive(type))
            if (key != null && value != null) fields[key] = value
            return JsonObject(fields)
        }

        /// `idle | leadIn:<slot> | armed:<slot> | working:<slot> | releasing:<slot> |
        /// resting:<slot> | paused(<inner>) | finished`.
        fun phaseText(phase: RunnerPhase): String = when (phase) {
            RunnerPhase.Idle -> "idle"
            is RunnerPhase.LeadIn -> "leadIn:${phase.slot}"
            is RunnerPhase.Armed -> "armed:${phase.slot}"
            is RunnerPhase.Working -> "working:${phase.slot}"
            is RunnerPhase.Releasing -> "releasing:${phase.slot}"
            is RunnerPhase.Resting -> "resting:${phase.slot}"
            is RunnerPhase.Paused -> "paused(${phaseText(phase.before)})"
            RunnerPhase.Finished -> "finished"
        }

        /// The readouts a `show()` pins. The four hand fields are null outside
        /// `alternateRounds`, the countdown ones while nothing counts down.
        fun shows(runner: SessionRunner, at: Double): JsonObject = JsonObject(
            linkedMapOf(
                "phase" to JsonPrimitive(phaseText(runner.phase)),
                "left" to JsonPrimitive(runner.handRecovery(Side.left, at = at)),
                "right" to JsonPrimitive(runner.handRecovery(Side.right, at = at)),
                "leftGrip" to JsonPrimitive(runner.handGrip(Side.left)?.key),
                "rightGrip" to JsonPrimitive(runner.handGrip(Side.right)?.key),
                "handSwitch" to JsonPrimitive(runner.isHandSwitch),
                "breakLeadIn" to JsonPrimitive(runner.isBreakLeadIn),
                "rep" to JsonPrimitive(runner.repInSet?.let { "${it.number}/${it.count}" }),
                "seconds" to JsonPrimitive(runner.secondsRemaining(at)),
                "total" to JsonPrimitive(runner.countdownTotalSeconds),
                "fraction" to JsonPrimitive(runner.phaseRemainingFraction(at)),
            ),
        )

        // MARK: - Layout

        /// Two-space indent to match every other fixture, with any object or array whose
        /// compact form fits on a line left compact — which is what keeps a 900-step trace
        /// one line per step instead of five thousand. Deterministic, so re-recording an
        /// unchanged engine produces byte-identical files.
        fun pretty(element: JsonElement, indent: String = ""): String {
            val compact = BlobCodec.write(element)
            if (compact.length <= 110) return compact
            val inner = "$indent  "
            return when (element) {
                is JsonArray -> element.joinToString(
                    separator = ",\n$inner", prefix = "[\n$inner", postfix = "\n$indent]",
                ) { pretty(it, inner) }
                is JsonObject -> element.entries.sortedBy { it.key }.joinToString(
                    separator = ",\n$inner", prefix = "{\n$inner", postfix = "\n$indent}",
                ) { (key, value) -> BlobCodec.write(JsonPrimitive(key)) + ": " + pretty(value, inner) }
                JsonNull, is JsonPrimitive -> compact
            }
        }
    }
}

/// The scenarios themselves — one per rule the runner has, drawn from the XCTest matrix.
///
/// Deliberately shorter than their XCTest twins: a scenario exists to pin the ENGINE's
/// answer on both platforms, and a 10 s hold at 80 Hz is 800 lines of nothing. Every
/// timing constant that matters (the 100 ms debounce, the 200 ms plausibility cliff, the
/// 1 s synthetic cap, the hysteresis band) is still crossed by real samples.
object RunnerScenarios {

    private val fourFinger = GripSpec(20, FingerSet.four, GripPosition.halfCrimp)

    /// **Set ids are FIXED, not `UUID.randomUUID()`.** The plan travels in the fixture as
    /// a canonical JSON string and is re-encoded on both sides as a byte check, so a
    /// random id would make every re-recording a diff and every round trip a lie.
    private fun setID(index: Int): java.util.UUID =
        java.util.UUID.fromString("5E7C0000-0000-4000-8000-%012d".format(index))

    /// Fixed scenarios retain their original timings; short holds are covered separately.
    private fun plan(
        reps: Int = 1,
        sets: Int = 1,
        hold: Int = 10,
        rest: Int = 20,
        setBreak: Int = 60,
        leadIn: Int = 0,
        threshold: Double = 2.0,
        mode: HandMode = HandMode.bothHands,
        startingHand: Side = Side.left,
    ): SessionPlan = SessionPlan(
        name = "Test",
        sets = (0 until sets).map { SetPlan(id = setID(it), grip = fourFinger, repsPerSide = reps) },
        handMode = mode,
        startingHand = startingHand,
        holdSeconds = hold,
        restSeconds = rest,
        setBreakSeconds = setBreak,
        leadInSeconds = leadIn,
        thresholdKg = threshold,
    )

    private fun banded(plan: SessionPlan): SessionPlan =
        plan.copy(sets = plan.sets.map { it.copy(targetLoKg = 20.0, targetHiKg = 30.0) })

    private const val pulling = 20.0
    private const val released = 0.2

    fun all(): List<RunnerTrace> = listOf(
        cleanRepAtTarget(),
        engageDebounce(),
        timerOnlyFullSession(),
        timerOnlyPauseBanksNothing(),
        timerOnlyHasNoArmedPhase(),
        timerOnlySkipsTheReleaseWait(),
        underTheBand(),
        overTheBand(),
        bandGateOffOverload(),
        bandGateOffStillStopsOnRelease(),
        bandGateBelowBanksOvershoot(),
        bandGateBelowStillStopsUnder(),
        broadcastEngagesOnFirstReading(),
        longDropNeverEndsTheRep(),
        shakyHold(),
        thresholdHoverEngagesOnce(),
        disconnectAndReconnect(),
        tareMidRep(),
        timestampWrap(),
        staleEpochFailsClosed(),
        armedHealAfterForegroundRace(),
        streamRestartMidHold(),
        skipRep(),
        skipSet(),
        skipWhileResting(),
        skipWhileReleasing(),
        skipEverySetFromTheRestScreen(),
        abortMidRep(),
        abortWhilePaused(),
        pauseResumeMidRep(),
        pauseResumeMidRest(),
        releaseGatedRestOn(),
        releaseGatedRestOff(),
        linkLostWhileReleasing(),
        finalPullNeverWaits(),
        leadInOnlyBeforeASetsFirstRep(),
        setBreakCountsDownToTheNextSet(),
        handsAlternate(),
        handsAlternateRightFirst(),
        emptyPlan(),
        syntheticGapCap(),
        coalescedAdvertisement(),
        deviceClockDropsTheWholeGap(),
        perHandMaxFreeze(),
        noRestWaitsForTheOtherHand(),
        lightBandLetsGoBelowItsOwnStart(),
        breakAndItsLeadInAreOneCountdown(),
        breakTheLeadInSwallows(),
        restAfterBothHands(),
        restAfterBothHandsRightFirstWithSkips(),
        restAfterBothHandsWithoutAGauge(),
        customExercise(),
        halfKiloThresholdLetsGo(),
        lightBandsStopWithoutAPull(),
        reconnectAtLetGoAsksAgain(),
        reconnectBetweenRoundsAsksAgain(),
        skippingPastTheOtherHandIsOneHold(),
    )

    /// A rep held cleanly to its target, banked and closed.
    private fun cleanRepAtTarget() = RunnerTrace("clean-rep-at-target", plan(hold = 3)).apply {
        start()
        hold(pulling, 3.6)
    }

    /// 120 ms of load is under the 100 ms debounce for the first three samples; letting
    /// go re-arms rather than starting.
    private fun engageDebounce() = RunnerTrace("engage-debounce", plan(hold = 3)).apply {
        start()
        hold(pulling, 0.12)
        hold(released, 0.2)
        hold(pulling, 0.6)
    }

    /// No gauge at all: count-in, hold, rest, both reps, on ticks alone.
    private fun timerOnlyFullSession() = RunnerTrace(
        "timer-only-full-session",
        plan(reps = 2, hold = 3, rest = 2, leadIn = 2),
        timerOnly = true,
    ).apply {
        start()
        wait(14.0)
    }

    /// A paused wall-clock hold banks none of the pause.
    private fun timerOnlyPauseBanksNothing() = RunnerTrace(
        "timer-only-pause-banks-nothing",
        plan(hold = 5, leadIn = 0),
        timerOnly = true,
    ).apply {
        start()
        wait(2.0)
        send(RunnerEvent.Pause)
        wait(6.0)
        send(RunnerEvent.Resume)
        wait(1.0)
    }

    /// Nothing can observe you taking the load, so the hold starts on the same beat.
    private fun timerOnlyHasNoArmedPhase() = RunnerTrace(
        "timer-only-has-no-armed-phase",
        plan(hold = 3, leadIn = 0),
        timerOnly = true,
    ).apply {
        start()
    }

    /// `waitForReleaseBeforeRest` is skipped with no gauge, or the session sits on LET GO
    /// waiting for a sample that never comes.
    private fun timerOnlySkipsTheReleaseWait() = RunnerTrace(
        "timer-only-skips-the-release-wait",
        plan(reps = 2, hold = 3, rest = 3, leadIn = 0).copy(waitForReleaseBeforeRest = true),
        timerOnly = true,
    ).apply {
        start()
        wait(4.0)
    }

    /// 12 kg is not a 20–30 kg rep: it never starts.
    private fun underTheBand() = RunnerTrace("under-the-band", banded(plan(hold = 3))).apply {
        start()
        hold(12.0, 2.0)
    }

    /// Over the ceiling stalls the clock the other way, then resumes in range.
    private fun overTheBand() = RunnerTrace("over-the-band", banded(plan(hold = 4))).apply {
        start()
        hold(25.0, 2.0)
        hold(45.0, 2.0)
        hold(25.0, 2.6)
    }

    /// With the gate off, double the ceiling banks the whole hold.
    private fun bandGateOffOverload() = RunnerTrace(
        "band-gate-off-overload",
        banded(plan(hold = 3)).copy(pausesOutsideTargetBand = false),
    ).apply {
        start()
        hold(60.0, 3.5)
    }

    /// What the switch must NOT loosen: letting go still stops the clock.
    private fun bandGateOffStillStopsOnRelease() = RunnerTrace(
        "band-gate-off-still-stops-on-release",
        banded(plan(hold = 6)).copy(pausesOutsideTargetBand = false),
    ).apply {
        start()
        hold(25.0, 2.0)
        hold(0.0, 1.5)
    }

    /// "Below range": a pull that lands OVER the band starts the clock and banks in full —
    /// the overshoot the GitHub issue (2026-10-01) asked to count.
    private fun bandGateBelowBanksOvershoot() = RunnerTrace(
        "band-gate-below-banks-overshoot",
        banded(plan(hold = 3)).withTargetBandGate(TargetBandGate.below),
    ).apply {
        start()
        hold(45.0, 3.5)
    }

    /// What "below range" keeps: the floor still stops the clock.
    private fun bandGateBelowStillStopsUnder() = RunnerTrace(
        "band-gate-below-still-stops-under",
        banded(plan(hold = 4)).withTargetBandGate(TargetBandGate.below),
    ).apply {
        start()
        hold(25.0, 2.0)
        hold(10.0, 2.0)
        hold(35.0, 2.6)
    }

    /// A broadcast scale: readings half a second apart, and the FIRST one inside the gate
    /// starts the rep instead of waiting out a debounce that costs a whole reading.
    private fun broadcastEngagesOnFirstReading() = RunnerTrace(
        "broadcast-engages-on-first-reading",
        plan(hold = 3),
        maxCreditedSampleGapSeconds = 1.0,
        engagesOnFirstReading = true,
    ).apply {
        start()
        repeat(9) {
            micros += 500_000u
            now += 0.5
            send(RunnerEvent.Sample(ForceSample(pulling, micros)))
        }
    }

    /// Eight seconds off the edge is still not a finished rep.
    private fun longDropNeverEndsTheRep() =
        RunnerTrace("long-drop-never-ends-the-rep", plan(hold = 4)).apply {
            start()
            hold(pulling, 2.0)
            hold(released, 8.0)
            hold(pulling, 2.5)
        }

    /// Dips pause accrual rather than resetting it, so the rep still banks its target.
    private fun shakyHold() = RunnerTrace("shaky-hold", plan(hold = 3)).apply {
        start()
        repeat(6) {
            hold(pulling, 0.6)
            hold(released, 0.6)
        }
    }

    /// 2.1 and 1.9 straddle ENGAGE and both sit above RELEASE — one engagement, no flicker.
    private fun thresholdHoverEngagesOnce() = RunnerTrace(
        "threshold-hover-engages-once",
        plan(hold = 30, threshold = 2.0),
    ).apply {
        start()
        repeat(8) {
            hold(2.1, 0.2)
            hold(1.9, 0.2)
        }
    }

    /// The outage is never credited as hang time, however far the device clock jumped.
    private fun disconnectAndReconnect() =
        RunnerTrace("disconnect-and-reconnect", plan(hold = 4)).apply {
            start()
            hold(pulling, 2.0)
            send(RunnerEvent.ConnectionLost)
            wait(3.0)
            micros += 3_000_000u
            send(RunnerEvent.ConnectionRestored)
            hold(pulling, 2.5)
        }

    /// The post-tare blip reads near zero through no fault of the climber.
    private fun tareMidRep() = RunnerTrace("tare-mid-rep", plan(hold = 5)).apply {
        start()
        hold(pulling, 2.0)
        send(RunnerEvent.TareCommitted)
        hold(released, 0.2)
        hold(pulling, 2.0)
    }

    /// The device's µs clock is a UInt32 and rolls over every ~71.6 minutes.
    private fun timestampWrap() = RunnerTrace("timestamp-wrap", plan(hold = 3)).apply {
        micros = UInt.MAX_VALUE - 60_000u
        start()
        hold(pulling, 3.6)
    }

    /// Consecutive stale batches can never authorize their own epoch; the explicit break
    /// can.
    private fun staleEpochFailsClosed() =
        RunnerTrace("stale-epoch-fails-closed", plan(hold = 5)).apply {
            start()
            hold(pulling, 1.0)
            deliverPacket(listOf(20f to 1_000u, 20f to 13_500u, 20f to 26_000u))
            deliverPacket(listOf(20f to 50_000u, 20f to 62_500u, 20f to 75_000u))
            send(RunnerEvent.StreamRestarted)
            deliverPacket(listOf(20f to 1_000u, 20f to 13_500u, 20f to 26_000u))
        }

    /// Queued pre-background data from epoch A wins the race and re-anchors; only the
    /// second, ARMED break lets the live epoch B back in.
    private fun armedHealAfterForegroundRace() =
        RunnerTrace("armed-heal-after-foreground-race", plan(hold = 5)).apply {
            start()
            hold(pulling, 1.0)
            send(RunnerEvent.StreamRestarted)
            deliverPacket(
                listOf(
                    20f to micros + 12_500u,
                    20f to micros + 25_000u,
                    20f to micros + 37_500u,
                ),
            )
            val liveEpochB = listOf(20f to 1_000u, 20f to 13_500u, 20f to 26_000u)
            deliverPacket(liveEpochB)
            send(RunnerEvent.StreamRestarted)
            deliverPacket(liveEpochB)
        }

    /// A restart preserves accrual and only resets the anchor.
    private fun streamRestartMidHold() =
        RunnerTrace("stream-restart-mid-hold", plan(hold = 5)).apply {
            start()
            hold(pulling, 1.0)
            send(RunnerEvent.StreamRestarted)
            send(RunnerEvent.Sample(ForceSample(pulling, 1_000u)))
            send(RunnerEvent.Sample(ForceSample(pulling, 13_500u)))
        }

    /// A skip still takes its rest.
    private fun skipRep() =
        RunnerTrace("skip-rep", plan(reps = 2, hold = 5, rest = 3)).apply {
            start()
            send(RunnerEvent.SkipRep, at = 1.0)
        }

    /// Everything still owed in the set is recorded as skipped.
    private fun skipSet() =
        RunnerTrace("skip-set", plan(reps = 3, sets = 2, hold = 5)).apply {
            start()
            send(RunnerEvent.SkipSet, at = 1.0)
        }

    /// From the REST screen the skip applies to the NEXT pull, never the finished one.
    private fun skipWhileResting() =
        RunnerTrace("skip-while-resting", plan(reps = 3, hold = 3, rest = 3)).apply {
            start()
            hold(pulling, 3.4)
            letGo()
            send(RunnerEvent.SkipRep)
        }

    /// And exactly the same from the LET GO screen.
    private fun skipWhileReleasing() =
        RunnerTrace("skip-while-releasing", plan(reps = 3, hold = 3, rest = 3)).apply {
            start()
            hold(pulling, 3.4)
            send(RunnerEvent.SkipRep)
        }

    /// The "37 of 36 pulls" regression: a summary can never exceed the plan it came from.
    private fun skipEverySetFromTheRestScreen() = RunnerTrace(
        "skip-every-set-from-the-rest-screen",
        plan(reps = 2, sets = 3, hold = 3, rest = 3, setBreak = 3),
    ).apply {
        start()
        hold(pulling, 3.4)
        letGo()
        repeat(6) {
            if (!runner.isFinished) {
                send(RunnerEvent.SkipSet)
                wait(3.2)
            }
        }
    }

    /// The rep in flight keeps the hang time it earned.
    private fun abortMidRep() =
        RunnerTrace("abort-mid-rep", plan(reps = 4, hold = 5)).apply {
            start()
            hold(pulling, 2.0)
            send(RunnerEvent.Abort)
        }

    /// And so does one aborted from behind the pause button — the regression that made
    /// a whole session unloggable.
    private fun abortWhilePaused() =
        RunnerTrace("abort-while-paused", plan(hold = 5)).apply {
            start()
            hold(pulling, 2.0)
            send(RunnerEvent.Pause)
            send(RunnerEvent.Abort)
        }

    /// The pause is not hang time.
    private fun pauseResumeMidRep() =
        RunnerTrace("pause-resume-mid-rep", plan(hold = 5)).apply {
            start()
            hold(pulling, 2.0)
            send(RunnerEvent.Pause)
            wait(5.0)
            micros += 5_000_000u
            send(RunnerEvent.Resume)
            hold(pulling, 2.0)
        }

    /// A paused rest steals none and gives none back.
    private fun pauseResumeMidRest() =
        RunnerTrace("pause-resume-mid-rest", plan(reps = 2, hold = 3, rest = 6)).apply {
            start()
            hold(pulling, 3.4)
            letGo()
            wait(2.0)
            send(RunnerEvent.Pause)
            wait(10.0)
            send(RunnerEvent.Resume)
            wait(4.4)
        }

    /// The hold ends on time; the REST waits for the hand to come off the edge.
    private fun releaseGatedRestOn() =
        RunnerTrace("release-gated-rest-on", plan(reps = 2, hold = 3, rest = 4)).apply {
            start()
            hold(pulling, 5.0)
            letGo()
            wait(4.2)
        }

    /// Off, the old fixed cadence is still available and still honest.
    private fun releaseGatedRestOff() = RunnerTrace(
        "release-gated-rest-off",
        plan(reps = 2, hold = 3, rest = 4).copy(waitForReleaseBeforeRest = false),
    ).apply {
        start()
        hold(pulling, 3.4)
    }

    /// You cannot wait for a release nobody can observe, so the rest starts anyway.
    private fun linkLostWhileReleasing() =
        RunnerTrace("link-lost-while-releasing", plan(reps = 2, hold = 3, rest = 4)).apply {
            start()
            hold(pulling, 3.4)
            send(RunnerEvent.ConnectionLost)
            wait(1.0)
        }

    /// The last pull owes no rest, so it never waits — the worst place to strand someone.
    private fun finalPullNeverWaits() =
        RunnerTrace("final-pull-never-waits", plan(reps = 2, hold = 3, rest = 4)).apply {
            start()
            hold(pulling, 3.4)
            letGo()
            wait(4.2)
            hold(pulling, 3.4)
        }

    /// Rep 2 of a set gets no count-in — you are already on the edge.
    private fun leadInOnlyBeforeASetsFirstRep() = RunnerTrace(
        "lead-in-only-before-a-sets-first-rep",
        plan(reps = 2, sets = 2, hold = 3, rest = 2, setBreak = 2, leadIn = 2),
    ).apply {
        start()
        wait(2.2)
        hold(pulling, 3.4)
        letGo()
        wait(2.2)
    }

    /// A 6 s break with a 3 s lead-in rests 3 s, and its ticks count down to the next set
    /// (6, 5, 4) so the lead-in carries on from 3 with the only 3-2-1.
    private fun setBreakCountsDownToTheNextSet() = RunnerTrace(
        "set-break-counts-down-to-the-next-set",
        plan(reps = 1, sets = 2, hold = 2, setBreak = 6, leadIn = 3),
        timerOnly = true,
    ).apply {
        start()
        wait(12.0)
    }

    /// Hands alternate across reps and reset at each set boundary.
    private fun handsAlternate() = RunnerTrace(
        "hands-alternate",
        plan(reps = 1, sets = 2, hold = 3, rest = 2, setBreak = 2, mode = HandMode.alternateEachRep),
    ).apply {
        start()
        repeat(4) {
            hold(pulling, 3.4)
            letGo()
            wait(2.2)
        }
    }

    /// The same session started on the RIGHT (Nuri's swap, 2026-09-18): every armed cue
    /// and every logged rep names the mirrored hand, and the reset at the set boundary is
    /// to the right as well.
    private fun handsAlternateRightFirst() = RunnerTrace(
        "hands-alternate-right-first",
        plan(
            reps = 1, sets = 2, hold = 3, rest = 2, setBreak = 2,
            mode = HandMode.alternateEachRep, startingHand = Side.right,
        ),
    ).apply {
        start()
        repeat(4) {
            hold(pulling, 3.4)
            letGo()
            wait(2.2)
        }
    }

    /// Nothing to run: it finishes rather than hanging.
    private fun emptyPlan() =
        RunnerTrace("empty-plan", SessionPlan(name = "Empty", sets = emptyList())).apply {
            start()
        }

    /// A synthetic clock's gap is CLAMPED, per sample: three five-second holes buy three
    /// seconds, not fifteen.
    private fun syntheticGapCap() = RunnerTrace(
        "synthetic-gap-cap",
        plan(hold = 30),
        maxCreditedSampleGapSeconds = 1.0,
    ).apply {
        start()
        hold(pulling, 1.0)
        repeat(3) {
            micros += 5_000_000u
            now += 5.0
            send(RunnerEvent.Sample(ForceSample(pulling, micros)))
        }
    }

    /// One coalesced advertisement from an 8 Hz scale is a 250 ms gap and ordinary
    /// sampling — it banks in full.
    private fun coalescedAdvertisement() = RunnerTrace(
        "coalesced-advertisement",
        plan(hold = 30),
        maxCreditedSampleGapSeconds = 1.0,
    ).apply {
        start()
        hold(pulling, 1.0)
        micros += 250_000u
        now += 0.25
        send(RunnerEvent.Sample(ForceSample(pulling, micros)))
    }

    /// The same gap on the one gauge that timestamps its own samples credits NOTHING.
    private fun deviceClockDropsTheWholeGap() =
        RunnerTrace("device-clock-drops-the-whole-gap", plan(hold = 30)).apply {
            start()
            hold(pulling, 1.0)
            micros += 5_000_000u
            now += 5.0
            send(RunnerEvent.Sample(ForceSample(pulling, micros)))
        }

    /// **The per-hand freeze.** 20–30 % of a 40 kg left and a 36 kg right is 8–12 and
    /// 7–11 kg, and each `RepSummary` records the band ITS hand was asked for. 10 kg sits
    /// inside both, so one trace exercises both hands.
    private fun perHandMaxFreeze() = RunnerTrace(
        "per-hand-max-freeze",
        SessionPlan(
            name = "Per hand",
            sets = listOf(SetPlan(id = setID(0), grip = fourFinger, repsPerSide = 1)),
            handMode = HandMode.alternateEachRep,
            holdSeconds = 3,
            restSeconds = 1,
            leadInSeconds = 0,
            targetLoPercent = 0.20,
            targetHiPercent = 0.30,
        ),
        maxes = listOf(
            Triple(fourFinger.key, Side.left, 40.0),
            Triple(fourFinger.key, Side.right, 36.0),
        ),
    ).apply {
        start()
        hold(10.0, 3.5)
        letGo()
        wait(1.2)
        hold(10.0, 3.5)
    }

    /// An exercise somebody named runs like any grip: its own max sets its target, and a
    /// max of the same hand on an ordinary grip never does.
    private fun customExercise(): RunnerTrace {
        val wrist = GripSpec(position = GripPosition.exercise("Wrist flexion")!!)
        return RunnerTrace(
            "custom-exercise",
            plan(sets = 2, hold = 2, rest = 1, setBreak = 2, mode = HandMode.alternateEachRep).let { p ->
                p.copy(
                    sets = listOf(p.sets[0].copy(grip = wrist), p.sets[1]),
                    targetLoPercent = 0.4,
                    targetHiPercent = 0.6,
                )
            },
            maxes = listOf(Triple(wrist.key, Side.both, 20.0), Triple(fourFinger.key, Side.left, 40.0)),
        ).apply {
            start()
            show()
            repeat(4) {
                hold(if (it < 2) 10.0 else pulling, 2.4)
                show()
                letGo()
                wait(2.2)
                show()
            }
        }
    }

    // MARK: - LET GO, the break and the rest per hand

    /// 0 s to the other hand: LET GO whatever the routine says about its rests, and for as
    /// long as the hand holds on. Without it the second pull starts on the first one's load.
    private fun noRestWaitsForTheOtherHand() = RunnerTrace(
        "no-rest-waits-for-the-other-hand",
        plan(reps = 1, sets = 2, hold = 2, rest = 0, setBreak = 0, mode = HandMode.alternateEachRep)
            .copy(waitForReleaseBeforeRest = false),
    ).apply {
        start()
        hold(pulling, 4.0)
        show()
        letGo()
        show()
        hold(pulling, 2.4)
        // The link dies on the edge, behind a pause: the next pull, never a 0 s countdown.
        send(RunnerEvent.Pause)
        send(RunnerEvent.ConnectionLost)
        show()
        send(RunnerEvent.ConnectionRestored)
        send(RunnerEvent.Resume)
        show()
        // Nobody saw this hand come off, so it is asked to before the other one pulls.
        hold(pulling, 1.0)
        show()
        letGo()
        show()
        hold(pulling, 2.4)
        letGo()
        hold(pulling, 2.4)
    }

    /// A 1.0–1.5 kg band sits under the session's own release line of 1.5 kg.
    private fun lightBandLetsGoBelowItsOwnStart() = RunnerTrace(
        "light-band-lets-go-below-its-own-start",
        plan(reps = 1, hold = 2, rest = 0, mode = HandMode.alternateEachRep)
            .let { p -> p.copy(sets = p.sets.map { it.copy(targetLoKg = 1.0, targetHiKg = 1.5) }) },
    ).apply {
        start()
        hold(1.2, 3.0)
        show()
        hold(0.9, 0.2)
        show()
        hold(1.2, 2.4)
    }

    /// At 0.5 kg the release line is half of it: 0.3 kg still counts, 0.2 kg does not, and
    /// LET GO ends on a gauge that reads exactly zero.
    private fun halfKiloThresholdLetsGo() = RunnerTrace(
        "half-kilo-threshold-lets-go",
        plan(reps = 2, hold = 2, rest = 2, threshold = 0.5),
    ).apply {
        start()
        hold(0.6, 0.6)
        hold(0.3, 0.4)
        hold(released, 0.4)
        hold(0.6, 1.4)
        show()
        hold(0.0, 0.2)
        show()
        wait(2.2)
        hold(0.6, 2.4)
    }

    /// A band from 0 kg, a 0.5 kg line and a 0.5–0.8 kg band: drift never starts one, and
    /// coming off stops all three.
    private fun lightBandsStopWithoutAPull() = RunnerTrace(
        "light-bands-stop-without-a-pull",
        plan(sets = 3, hold = 2, setBreak = 2).let { p ->
            p.copy(sets = p.sets.zip(listOf(0.0 to 10.0, 0.5 to 0.5, 0.5 to 0.8)) { set, (lo, hi) ->
                set.copy(targetLoKg = lo, targetHiKg = hi)
            })
        },
    ).apply {
        start()
        for (kg in listOf(5.0, 0.5, 0.6)) {
            hold(released, 0.6)
            hold(kg, 1.0)
            hold(released, 0.4)
            hold(kg, 1.4)
            letGo()
            wait(2.2)
        }
    }

    /// The link goes at LET GO with nothing to count down. The other hand's pull arms, but the
    /// load that comes back with the link is LET GO again until it has been seen to end.
    private fun reconnectAtLetGoAsksAgain() = RunnerTrace(
        "reconnect-at-let-go-asks-again",
        plan(reps = 2, hold = 2, rest = 0, mode = HandMode.alternateEachRep),
    ).apply {
        start()
        hold(pulling, 2.4)
        send(RunnerEvent.ConnectionLost)
        show()
        wait(1.0)
        send(RunnerEvent.ConnectionRestored)
        send(RunnerEvent.StreamRestarted)
        hold(pulling, 1.0)
        show()
        letGo()
        show()
        hold(pulling, 2.4)
        // Paused first, and resumed before the link is back.
        send(RunnerEvent.Pause)
        send(RunnerEvent.ConnectionLost)
        send(RunnerEvent.Resume)
        send(RunnerEvent.ConnectionRestored)
        hold(pulling, 0.6)
        show()
        letGo()
        // Skipped with nothing to see it: the same hand may hold on, the other may not.
        hold(pulling, 1.0)
        send(RunnerEvent.ConnectionLost)
        send(RunnerEvent.SkipRep)
        send(RunnerEvent.ConnectionRestored)
        hold(pulling, 0.6)
        show()
        // Let go while the link was down: the first reading says so.
        send(RunnerEvent.ConnectionLost)
        send(RunnerEvent.ConnectionRestored)
        letGo()
        hold(pulling, 2.4)
    }

    /// The same between rounds, where each hand's rest starts when it is seen to let go.
    private fun reconnectBetweenRoundsAsksAgain() = RunnerTrace(
        "reconnect-between-rounds-asks-again",
        plan(reps = 2, hold = 2, rest = 0, mode = HandMode.alternateRounds),
    ).apply {
        start()
        hold(pulling, 2.4)
        send(RunnerEvent.ConnectionLost)
        show()
        send(RunnerEvent.ConnectionRestored)
        hold(pulling, 0.6)
        show()
        letGo()
        show()
        hold(pulling, 2.4)
    }

    /// The other hand's pull is skipped before anybody saw this one let go: without a link, then
    /// behind a pause. This hand is next again, and holds on.
    private fun skippingPastTheOtherHandIsOneHold() = RunnerTrace(
        "skipping-past-the-other-hand-is-one-hold",
        plan(reps = 3, hold = 2, rest = 0, mode = HandMode.alternateEachRep),
    ).apply {
        start()
        hold(pulling, 2.4)
        send(RunnerEvent.ConnectionLost)
        send(RunnerEvent.SkipRep)
        show()
        send(RunnerEvent.ConnectionRestored)
        hold(pulling, 2.4)
        show()
        send(RunnerEvent.Pause)
        send(RunnerEvent.ConnectionLost)
        send(RunnerEvent.ConnectionRestored)
        hold(pulling, 0.4)
        send(RunnerEvent.Resume)
        send(RunnerEvent.SkipRep)
        show()
        hold(pulling, 2.4)
        show()
        letGo()
        hold(pulling, 2.4)
    }

    /// 12 s with a 4 s lead-in is one countdown of 12, paused in either half; then a lead-in
    /// after Skip set, which is its own.
    private fun breakAndItsLeadInAreOneCountdown() = RunnerTrace(
        "break-and-its-lead-in-are-one-countdown",
        plan(reps = 1, sets = 3, hold = 2, setBreak = 12, leadIn = 4),
        timerOnly = true,
    ).apply {
        start()
        show()
        wait(6.2)
        show()
        wait(3.0)
        send(RunnerEvent.Pause)
        wait(5.0)
        show()
        send(RunnerEvent.Resume)
        wait(6.0)
        send(RunnerEvent.Pause)
        wait(5.0)
        show()
        send(RunnerEvent.Resume)
        wait(1.0)
        send(RunnerEvent.SkipSet)
        show()
        wait(6.4)
    }

    /// 3 s with a 5 s lead-in: nothing is left of the break, and the lead-in still waits.
    private fun breakTheLeadInSwallows() = RunnerTrace(
        "break-the-lead-in-swallows",
        plan(reps = 1, sets = 2, hold = 2, setBreak = 3, leadIn = 5),
    ).apply {
        start()
        wait(5.2)
        hold(pulling, 2.4)
        show()
        letGo()
        show()
        wait(5.2)
        hold(pulling, 2.4)
    }

    private val frontTwo = GripSpec(15, FingerSet.frontTwo, GripPosition.halfCrimp)

    /// Some reps, then one on another grip, so each hand has its own next grip to show.
    private fun rounds(startingHand: Side = Side.left, reps: Int = 2, rest: Int = 6): SessionPlan = plan(
        reps = reps, sets = 2, hold = 2, rest = rest, setBreak = 9, leadIn = 3,
        mode = HandMode.alternateRounds, startingHand = startingHand,
    ).let { p -> p.copy(sets = listOf(p.sets[0], p.sets[1].copy(grip = frontTwo, repsPerSide = 1))) }

    /// Left, right as soon as it lets go, then what is left of left's 6 s: about 3, about 1 when
    /// right holds on for 2 s more, and none when right is slow to pull.
    private fun restAfterBothHands() = RunnerTrace("rest-after-both-hands", rounds(reps = 4)).apply {
        start()
        show()
        wait(3.2)
        show()
        repeat(10) { pull ->
            if (pull == 5) wait(4.0)
            hold(pulling, 1.0)
            show()
            hold(pulling, if (pull == 3) 3.4 else 1.4)
            show()
            letGo()
            show()
            wait(0.5)
            show()
            wait(if (pull == 7) 9.0 else if (pull % 2 == 1) 3.0 else 0.2)
            show()
        }
    }

    /// The same routine with no gauge to wait for: never less than 5 s to swap hands.
    private fun restAfterBothHandsWithoutAGauge() = RunnerTrace(
        "rest-after-both-hands-without-a-gauge", rounds(rest = 14), timerOnly = true,
    ).apply {
        start()
        repeat(24) {
            wait(2.0)
            show()
        }
    }

    /// The same, right hand first, through every kind of skip.
    private fun restAfterBothHandsRightFirstWithSkips() = RunnerTrace(
        "rest-after-both-hands-right-first-with-skips",
        rounds(startingHand = Side.right),
    ).apply {
        start()
        wait(3.2)
        // Skipped while it runs: the left hand has not pulled yet, so it is on at once.
        hold(pulling, 1.0)
        letGo()
        send(RunnerEvent.SkipRep)
        show()
        wait(6.2)
        hold(pulling, 2.4)
        show()
        // Skipped at LET GO: the left hand is still the one on the edge.
        send(RunnerEvent.SkipRep)
        show()
        letGo()
        show()
        wait(3.0)
        // The rest of the set, from the rest screen: the next set's own lead-in.
        send(RunnerEvent.SkipSet)
        show()
        wait(3.2)
        hold(pulling, 2.4)
        letGo()
        show()
        send(RunnerEvent.Abort)
        show()
    }
}

/// Regenerates `Fixtures/runner/*.json`, or — by default — proves the files on disk are
/// exactly what this engine records.
class RunnerTraceTests {

    @Test
    fun theRecordedScenariosMatchTheFixturesOnDisk() {
        val recording = System.getProperty("getagrip.record") != null
        val directory = File(Fixtures.root, "runner")
        if (recording) directory.mkdirs()

        for (trace in RunnerScenarios.all()) {
            val text = RunnerTrace.pretty(trace.document()) + "\n"
            val file = File(directory, "${trace.name}.json")
            if (recording) {
                file.writeText(text)
            } else {
                assertEquals(
                    text, file.readText(),
                    "${trace.name}: the fixture on disk is not what this engine records. " +
                        "Regenerate deliberately with -Dgetagrip.record=1 and re-run the oracle.",
                )
            }
        }
    }
}
