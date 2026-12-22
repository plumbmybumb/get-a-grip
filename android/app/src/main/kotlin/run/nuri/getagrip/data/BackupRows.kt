// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.data

import run.nuri.getagrip.engine.BackupCriticalForce
import run.nuri.getagrip.engine.BackupMax
import run.nuri.getagrip.engine.BackupRoutine
import run.nuri.getagrip.engine.BackupRow
import run.nuri.getagrip.engine.BackupWorkout
import run.nuri.getagrip.engine.SessionPlan

// A stored row and its line in a backup hold the same columns under the same names, so moving
// one is a plain copy. Never through an entity's own makers: those work a finished session's
// numbers out again, and encoding a blob drops what a newer app put in it.

/// Everything one person has stored, read at one moment.
class StoredRows(
    val routines: List<SessionTemplateEntity>,
    val logs: List<WorkoutLogEntity>,
    val maxes: List<MaxRecordEntity>,
    val criticalForce: List<CriticalForceRecordEntity>,
) {
    /// In the order both apps write them. By the id's TEXT: `UUID` itself compares signed
    /// halves.
    fun forBackup(): List<BackupRow> =
        routines.sortedWith(compareBy({ it.createdAt.toEpochMilli() }, { it.id.toString() })).map { it.forBackup() } +
            logs.sortedWith(compareBy({ it.startedAt.toEpochMilli() }, { it.id.toString() })).map { it.forBackup() } +
            maxes.sortedWith(compareBy({ it.recordedAt.toEpochMilli() }, { it.id.toString() })).map { it.forBackup() } +
            criticalForce.sortedWith(compareBy({ it.recordedAt.toEpochMilli() }, { it.id.toString() }))
                .map { it.forBackup() }
}

fun SessionTemplateEntity.forBackup() = BackupRoutine(
    id = id,
    name = name,
    handModeRaw = handModeRaw,
    startingHandRaw = startingHandRaw,
    holdSeconds = holdSeconds,
    restSeconds = restSeconds,
    setBreakSeconds = setBreakSeconds,
    leadInSeconds = leadInSeconds,
    thresholdKg = thresholdKg,
    waitForReleaseBeforeRest = waitForReleaseBeforeRest,
    pausesOutsideTargetBand = pausesOutsideTargetBand,
    pausesAboveTargetBand = pausesAboveTargetBand,
    targetLoPercent = targetLoPercent,
    targetHiPercent = targetHiPercent,
    setsData = setsData,
    sessionsPerDay = sessionsPerDay,
    remindersData = remindersData,
    parkedRemindersData = parkedRemindersData,
    remindersEnabled = remindersEnabled,
    isOnDemand = isOnDemand,
    sortIndex = sortIndex,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

/// `sortIndex` and `remindersEnabled` are asked for because they are never the file's to say:
/// its place in the list and its reminder switch belong to whoever receives it.
fun BackupRoutine.toEntity(sortIndex: Int, remindersEnabled: Boolean) = SessionTemplateEntity(
    id = id,
    name = name.ifEmpty { SessionPlan().name },
    handModeRaw = handModeRaw,
    startingHandRaw = startingHandRaw,
    holdSeconds = holdSeconds,
    restSeconds = restSeconds,
    setBreakSeconds = setBreakSeconds,
    leadInSeconds = leadInSeconds,
    thresholdKg = thresholdKg,
    waitForReleaseBeforeRest = waitForReleaseBeforeRest,
    pausesOutsideTargetBand = pausesOutsideTargetBand,
    pausesAboveTargetBand = pausesAboveTargetBand,
    targetLoPercent = targetLoPercent,
    targetHiPercent = targetHiPercent,
    setsData = setsData,
    sessionsPerDay = sessionsPerDay,
    remindersData = remindersData,
    parkedRemindersData = parkedRemindersData,
    remindersEnabled = remindersEnabled,
    isOnDemand = isOnDemand,
    sortIndex = sortIndex,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun WorkoutLogEntity.forBackup() = BackupWorkout(
    id = id,
    startedAt = startedAt,
    finishedAt = finishedAt,
    dayKey = dayKey,
    templateID = templateID,
    templateName = templateName,
    planData = planData,
    resultsData = resultsData,
    sessionsPerDayTarget = sessionsPerDayTarget,
    totalHeldSeconds = totalHeldSeconds,
    peakKg = peakKg,
    avgKg = avgKg,
    completedReps = completedReps,
    plannedReps = plannedReps,
    rpe = rpe,
    fingerStrainRaw = fingerStrainRaw,
    durationMinutes = durationMinutes,
    notes = notes,
    kindRaw = kindRaw,
)

fun BackupWorkout.toEntity() = WorkoutLogEntity(
    id = id,
    startedAt = startedAt,
    finishedAt = finishedAt,
    dayKey = dayKey,
    templateID = templateID,
    templateName = templateName,
    planData = planData,
    resultsData = resultsData,
    sessionsPerDayTarget = sessionsPerDayTarget,
    totalHeldSeconds = totalHeldSeconds,
    peakKg = peakKg,
    avgKg = avgKg,
    completedReps = completedReps,
    plannedReps = plannedReps,
    rpe = rpe,
    fingerStrainRaw = fingerStrainRaw,
    durationMinutes = durationMinutes,
    notes = notes,
    kindRaw = kindRaw,
)

fun MaxRecordEntity.forBackup() = BackupMax(
    id = id,
    edgeMM = edgeMM,
    fingersRaw = fingersRaw,
    positionRaw = positionRaw,
    kg = kg,
    recordedAt = recordedAt,
    sourceRaw = sourceRaw,
    sideRaw = sideRaw,
    note = note,
    durationSeconds = durationSeconds,
)

fun BackupMax.toEntity() = MaxRecordEntity(
    id = id,
    edgeMM = edgeMM,
    fingersRaw = fingersRaw,
    positionRaw = positionRaw,
    kg = kg,
    recordedAt = recordedAt,
    sourceRaw = sourceRaw,
    sideRaw = sideRaw,
    note = note,
    durationSeconds = durationSeconds,
)

fun CriticalForceRecordEntity.forBackup() = BackupCriticalForce(
    id = id,
    edgeMM = edgeMM,
    fingersRaw = fingersRaw,
    positionRaw = positionRaw,
    sideRaw = sideRaw,
    recordedAt = recordedAt,
    protocolKey = protocolKey,
    criticalForceKg = criticalForceKg,
    wPrimeKgS = wPrimeKgS,
    peakKg = peakKg,
    endForceKg = endForceKg,
    repsRun = repsRun,
    restsKept = restsKept,
    restsTotal = restsTotal,
    bodyMassKg = bodyMassKg,
    maxAtTestKg = maxAtTestKg,
    repsData = repsData,
    traceData = traceData,
    note = note,
)

fun BackupCriticalForce.toEntity() = CriticalForceRecordEntity(
    id = id,
    edgeMM = edgeMM,
    fingersRaw = fingersRaw,
    positionRaw = positionRaw,
    sideRaw = sideRaw,
    recordedAt = recordedAt,
    protocolKey = protocolKey,
    criticalForceKg = criticalForceKg,
    wPrimeKgS = wPrimeKgS,
    peakKg = peakKg,
    endForceKg = endForceKg,
    repsRun = repsRun,
    restsKept = restsKept,
    restsTotal = restsTotal,
    bodyMassKg = bodyMassKg,
    maxAtTestKg = maxAtTestKg,
    repsData = repsData,
    traceData = traceData,
    note = note,
)
