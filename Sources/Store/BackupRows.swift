// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation

// A stored row and its line in a backup hold the same columns under the same names, so
// moving one is a plain copy. Never through a model's own setters: those work a finished
// session's numbers out again, and encoding a blob drops what a newer app put in it.

extension BackupRoutine {
    init(_ stored: SessionTemplate) {
        self.init(id: stored.id,
                  name: stored.name,
                  handModeRaw: stored.handModeRaw,
                  startingHandRaw: stored.startingHandRaw,
                  holdSeconds: stored.holdSeconds,
                  restSeconds: stored.restSeconds,
                  setBreakSeconds: stored.setBreakSeconds,
                  leadInSeconds: stored.leadInSeconds,
                  thresholdKg: stored.thresholdKg,
                  waitForReleaseBeforeRest: stored.waitForReleaseBeforeRest,
                  pausesOutsideTargetBand: stored.pausesOutsideTargetBand,
                  pausesAboveTargetBand: stored.pausesAboveTargetBand,
                  targetLoPercent: stored.targetLoPercent,
                  targetHiPercent: stored.targetHiPercent,
                  setsData: stored.setsData,
                  sessionsPerDay: stored.sessionsPerDay,
                  remindersData: stored.remindersData,
                  parkedRemindersData: stored.parkedRemindersData,
                  remindersEnabled: stored.remindersEnabled,
                  isOnDemand: stored.isOnDemand,
                  sortIndex: stored.sortIndex,
                  createdAt: stored.createdAt,
                  updatedAt: stored.updatedAt)
    }
}

extension SessionTemplate {
    /// A routine this database has never had. It never arrives with its reminders on: they
    /// would ring on a second device, or for somebody who has none.
    convenience init(_ row: BackupRoutine, sortIndex: Int) {
        self.init(draft: RoutineDraft(), sortIndex: sortIndex)
        id = row.id
        remindersEnabled = false
        take(row)
    }

    /// Everything but its place in the list and its reminder switch, which belong here.
    func take(_ row: BackupRoutine) {
        name = row.name.isEmpty ? SessionPlan().name : row.name
        handModeRaw = row.handModeRaw
        startingHandRaw = row.startingHandRaw
        holdSeconds = row.holdSeconds
        restSeconds = row.restSeconds
        setBreakSeconds = row.setBreakSeconds
        leadInSeconds = row.leadInSeconds
        thresholdKg = row.thresholdKg
        waitForReleaseBeforeRest = row.waitForReleaseBeforeRest
        pausesOutsideTargetBand = row.pausesOutsideTargetBand
        pausesAboveTargetBand = row.pausesAboveTargetBand
        targetLoPercent = row.targetLoPercent
        targetHiPercent = row.targetHiPercent
        setsData = row.setsData
        sessionsPerDay = row.sessionsPerDay
        remindersData = row.remindersData
        parkedRemindersData = row.parkedRemindersData
        isOnDemand = row.isOnDemand
        createdAt = row.createdAt
        updatedAt = row.updatedAt
    }
}

extension BackupWorkout {
    init(_ stored: WorkoutLog) {
        self.init(id: stored.id,
                  startedAt: stored.startedAt,
                  finishedAt: stored.finishedAt,
                  dayKey: stored.dayKey,
                  templateID: stored.templateID,
                  templateName: stored.templateName,
                  planData: stored.planData,
                  resultsData: stored.resultsData,
                  sessionsPerDayTarget: stored.sessionsPerDayTarget,
                  totalHeldSeconds: stored.totalHeldSeconds,
                  peakKg: stored.peakKg,
                  avgKg: stored.avgKg,
                  completedReps: stored.completedReps,
                  plannedReps: stored.plannedReps,
                  rpe: stored.rpe,
                  fingerStrainRaw: stored.fingerStrainRaw,
                  durationMinutes: stored.durationMinutes,
                  notes: stored.notes,
                  kindRaw: stored.kindRaw)
    }
}

extension WorkoutLog {
    convenience init(_ row: BackupWorkout) {
        self.init(plan: SessionPlan(sets: []), templateID: row.templateID, templateName: row.templateName,
                  sessionsPerDayTarget: 1, reps: [], startedAt: row.startedAt, finishedAt: row.finishedAt,
                  day: DayStamp(raw: row.dayKey))
        id = row.id
        planData = row.planData
        resultsData = row.resultsData
        sessionsPerDayTarget = row.sessionsPerDayTarget
        totalHeldSeconds = row.totalHeldSeconds
        peakKg = row.peakKg
        avgKg = row.avgKg
        completedReps = row.completedReps
        plannedReps = row.plannedReps
        rpe = row.rpe
        fingerStrainRaw = row.fingerStrainRaw
        durationMinutes = row.durationMinutes
        notes = row.notes
        kindRaw = row.kindRaw
    }
}

extension BackupMax {
    init(_ stored: MaxRecord) {
        self.init(id: stored.id,
                  edgeMM: stored.edgeMM,
                  fingersRaw: stored.fingersRaw,
                  positionRaw: stored.positionRaw,
                  kg: stored.kg,
                  recordedAt: stored.recordedAt,
                  sourceRaw: stored.sourceRaw,
                  sideRaw: stored.sideRaw,
                  note: stored.note,
                  durationSeconds: stored.durationSeconds)
    }
}

extension MaxRecord {
    convenience init(_ row: BackupMax) {
        self.init(grip: GripSpec(), kg: row.kg, source: .manual, recordedAt: row.recordedAt)
        id = row.id
        edgeMM = row.edgeMM
        fingersRaw = row.fingersRaw
        positionRaw = row.positionRaw
        sourceRaw = row.sourceRaw
        sideRaw = row.sideRaw
        note = row.note
        durationSeconds = row.durationSeconds
    }
}

extension BackupCriticalForce {
    init(_ stored: CriticalForceRecord) {
        self.init(id: stored.id,
                  edgeMM: stored.edgeMM,
                  fingersRaw: stored.fingersRaw,
                  positionRaw: stored.positionRaw,
                  sideRaw: stored.sideRaw,
                  recordedAt: stored.recordedAt,
                  protocolKey: stored.protocolKey,
                  criticalForceKg: stored.criticalForceKg,
                  wPrimeKgS: stored.wPrimeKgS,
                  peakKg: stored.peakKg,
                  endForceKg: stored.endForceKg,
                  repsRun: stored.repsRun,
                  restsKept: stored.restsKept,
                  restsTotal: stored.restsTotal,
                  bodyMassKg: stored.bodyMassKg,
                  maxAtTestKg: stored.maxAtTestKg,
                  repsData: stored.repsData,
                  traceData: stored.traceData,
                  note: stored.note)
    }
}

extension CriticalForceRecord {
    convenience init(_ row: BackupCriticalForce) {
        self.init(grip: GripSpec(), side: .both,
                  result: CriticalForceResult(protocolUsed: .standard, criticalForceKg: row.criticalForceKg,
                                              wPrimeKgS: row.wPrimeKgS, peakKg: row.peakKg,
                                              endForceKg: row.endForceKg, reps: [], criticalForceReps: 1...1),
                  trace: row.traceData, bodyMassKg: row.bodyMassKg, maxAtTestKg: row.maxAtTestKg,
                  recordedAt: row.recordedAt)
        id = row.id
        edgeMM = row.edgeMM
        fingersRaw = row.fingersRaw
        positionRaw = row.positionRaw
        sideRaw = row.sideRaw
        protocolKey = row.protocolKey
        repsRun = row.repsRun
        restsKept = row.restsKept
        restsTotal = row.restsTotal
        repsData = row.repsData
        note = row.note
    }
}
