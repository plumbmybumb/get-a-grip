// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.engine

import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.UUID

/// The rows of `Fixtures/backup/sample.jsonl`, built from the app's own types the way the app
/// stores them. `BackupSample.swift` builds the same rows, and both must come out as that file.
object BackupSample {
    val now: Instant = Instant.ofEpochMilli(1_766_300_000_123)

    val header = BackupHeader(exportedAt = now, profileName = "Zoé & Max 🧗", bodyMassKg = 68.45)

    fun id(number: Int): UUID = UUID.fromString("0BACC0DE-0000-4000-8000-" + "%012d".format(number))

    private fun time(millisAgo: Long): Instant = now.minusMillis(millisAgo)
    private const val DAY = 86_400_000L

    private val wrist = GripSpec(position = GripPosition.exercise("Wrist flexion / 30°")!!)

    private val plan = SessionPlan(
        name = "Daily \"no-hangs\" / é",
        sets = listOf(
            SetPlan(
                id = id(901), grip = GripSpec(), repsPerSide = 3, targetLoPercent = 0.2, targetHiPercent = 0.3,
                targetMaxSeconds = 10, targetBasisRaw = "criticalForce",
            ),
            SetPlan(
                id = id(902),
                grip = GripSpec(
                    edgeMM = 15,
                    fingers = FingerSet.of(listOf(FingerSet.index, FingerSet.middle, FingerSet.thumb)),
                    position = GripPosition.pinch,
                ),
                repsPerSide = 100, holdSeconds = 1, restSeconds = 0, targetLoKg = 0.0, targetHiKg = 12.345678901234567,
            ),
            SetPlan(id = id(903), grip = wrist, repsPerSide = 0, targetBasisRaw = "aWordFromLater2"),
        ),
        startingHand = Side.right,
        thresholdKg = 0.1,
        pausesAboveTargetBand = false,
        targetLoPercent = 0.01,
        targetHiPercent = 1.0,
    )

    val pulls: List<RepSummary> = (0 until 4).map { index ->
        RepSummary(
            setIndex = index / 2,
            repIndex = index,
            side = if (index % 2 == 0) Side.left else Side.right,
            grip = if (index == 3) wrist else GripSpec(),
            heldSeconds = 10 + index.toDouble() / 3,
            peakKg = 20.1 * index.toDouble(),
            avgKg = index.toDouble() / 7,
            targetLoKg = if (index == 0) null else 8.4,
            targetHiKg = if (index == 0) null else 12.6,
            outcome = listOf(
                RepOutcome.completed, RepOutcome.earlyRelease, RepOutcome.skipped, RepOutcome.completed,
            )[index],
            startedElapsedSeconds = if (index == 0) null else index.toDouble() * 1.1,
            endedElapsedSeconds = if (index == 0) null else index.toDouble() * 1.1 + 0.00001,
        )
    }

    val routine = BackupRoutine(
        id = id(1), name = plan.name, handModeRaw = plan.handMode.rawValue, startingHandRaw = "right",
        holdSeconds = 10, restSeconds = 20, setBreakSeconds = 60, leadInSeconds = 5, thresholdKg = 0.1,
        waitForReleaseBeforeRest = true, pausesOutsideTargetBand = true, pausesAboveTargetBand = false,
        targetLoPercent = 0.17, targetHiPercent = 0.22, setsData = BlobCodec.encodeAll(plan.sets)!!,
        sessionsPerDay = 2, remindersData = "[480,1140]", parkedRemindersData = "[]",
        remindersEnabled = true, isOnDemand = false, sortIndex = 0,
        createdAt = time(DAY * 300), updatedAt = time(500),
    )

    /// Every optional column empty, and words from a later version.
    val bareRoutine = BackupRoutine(
        id = id(2), name = "", handModeRaw = "aModeFromLater", startingHandRaw = "left",
        holdSeconds = 1, restSeconds = 0, setBreakSeconds = 0, leadInSeconds = 0, thresholdKg = 30.0,
        waitForReleaseBeforeRest = false, pausesOutsideTargetBand = false, pausesAboveTargetBand = true,
        targetLoPercent = null, targetHiPercent = null, setsData = "",
        sessionsPerDay = 1, remindersData = "", parkedRemindersData = "",
        remindersEnabled = false, isOnDemand = true, sortIndex = 1,
        createdAt = time(DAY * 200), updatedAt = time(DAY),
    )

    val session = BackupWorkout(
        id = id(11), startedAt = time(7_200_000), finishedAt = time(5_939_877), dayKey = 20_442, templateID = id(1),
        templateName = plan.name, planData = BlobCodec.encode(plan)!!, resultsData = BlobCodec.encodeAll(pulls)!!,
        sessionsPerDayTarget = 2, totalHeldSeconds = 42.123456789, peakKg = 60.3, avgKg = 0.1 + 0.2,
        completedReps = 2, plannedReps = 206, rpe = null, fingerStrainRaw = null, durationMinutes = null,
        notes = "", kindRaw = SessionKind.hang.rawValue,
    )

    val climb = BackupWorkout(
        id = id(12), startedAt = time(3_600_000), finishedAt = time(3_600_000), dayKey = 20_442, templateID = null,
        templateName = "Climbing", planData = BlobCodec.encode(SessionPlan(name = "Climbing"))!!,
        resultsData = "[]", sessionsPerDayTarget = 1, totalHeldSeconds = 0.0, peakKg = 0.0, avgKg = 0.0,
        completedReps = 0, plannedReps = 0, rpe = 7, fingerStrainRaw = 3, durationMinutes = 95,
        notes = "Line one\n\tline \"two\" \\ é 日本 🧗‍♀️", kindRaw = SessionKind.climbLimit.rawValue,
    )

    val peak = BackupMax(
        id = id(21), edgeMM = 20, fingersRaw = "IMRL", positionRaw = "halfCrimp", kg = 48.35,
        recordedAt = time(DAY * 30), sourceRaw = "measured", sideRaw = "left", note = "", durationSeconds = 0,
    )

    val exerciseMax = BackupMax(
        id = id(22), edgeMM = wrist.edgeMM, fingersRaw = wrist.fingers.token, positionRaw = wrist.position.rawValue,
        kg = 1000.0, recordedAt = time(DAY), sourceRaw = "manual", sideRaw = "both", note = "Cold",
        durationSeconds = 10,
    )

    val test = BackupCriticalForce(
        id = id(31), edgeMM = 20, fingersRaw = "IMRL", positionRaw = "halfCrimp", sideRaw = "right",
        recordedAt = time(43_200_000), protocolKey = "7:3x24", criticalForceKg = 18.25, wPrimeKgS = 1534.5,
        peakKg = 35.5, endForceKg = 17.9, repsRun = 24, restsKept = 22, restsTotal = 23,
        bodyMassKg = 68.45, maxAtTestKg = null,
        repsData = BlobCodec.encodeAll(
            listOf(
                CriticalForceRep(
                    index = 0, meanKg = 30.123, peakKg = 35.5, endKg = 29.99, impulseKgS = 210.861,
                    coverage = 1.0, restLoadSeconds = 0.25,
                ),
                CriticalForceRep(
                    index = 1, meanKg = null, peakKg = 0.0, endKg = null, impulseKgS = 0.0,
                    coverage = 1.0 / 3, restLoadSeconds = null,
                ),
            ),
        )!!,
        traceData = CriticalForceTrace.encode(
            (0 until 30).map { CriticalForcePoint(t = it.toDouble() / 10, kg = it.toDouble() * 1.37) },
        ),
        note = "",
    )

    val rows: List<BackupRow> = listOf(routine, bareRoutine, session, climb, peak, exerciseMax, test)

    /// The whole file for `rows`, and how many did not go in.
    fun file(rows: List<BackupRow>, header: BackupHeader = this.header): Pair<ByteArray, Int> {
        val writer = BackupWriter(header)
        val out = ByteArrayOutputStream()
        out.write(writer.firstLine)
        for (row in rows) writer.line(row)?.let { out.write(it) }
        out.write(writer.lastLine)
        return out.toByteArray() to writer.leftOut
    }
}
