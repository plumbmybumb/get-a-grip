// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import run.nuri.getagrip.data.CriticalForceRecordEntity
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.data.MaxRecordEntity
import run.nuri.getagrip.data.SessionTemplateEntity
import run.nuri.getagrip.engine.CriticalForceProtocol
import run.nuri.getagrip.engine.CriticalForceResult
import run.nuri.getagrip.engine.GripPosition
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.MaxSource
import run.nuri.getagrip.engine.RoutineDraft
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.store.DayClock
import run.nuri.getagrip.store.InMemoryRoutineSettings
import run.nuri.getagrip.store.RecordingAlarmScheduler
import run.nuri.getagrip.store.RoomStoreGateway
import run.nuri.getagrip.store.TemplateStore
import run.nuri.getagrip.ui.components.usedExercises
import run.nuri.getagrip.ui.history.heaviestCurrentMax
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull

/// The names on offer beside "Other…", and what an exercise is left out of.
///
/// The twin of Tests/UsedExercisesTests.swift.
@RunWith(RobolectricTestRunner::class)
class UsedExercisesTests {
    private fun exercise(name: String) = GripSpec(position = GripPosition.exercise(name)!!)
    private fun at(day: Int) = Instant.ofEpochSecond(1_800_000_000 + day * 86_400L)
    private fun max(grip: GripSpec, day: Int, kg: Double = 20.0, seconds: Int = 0) =
        MaxRecordEntity.from(grip, kg, MaxSource.manual, recordedAt = at(day), seconds = seconds)
    private fun routine(grips: List<GripSpec>, day: Int) = SessionTemplateEntity.from(
        RoutineDraft.blank("Routine").let { it.copy(plan = it.plan.copy(sets = grips.map { grip -> SetPlan(grip = grip, repsPerSide = 3) })) },
        sortIndex = 0, now = at(day))
    private fun test(grip: GripSpec, day: Int) = CriticalForceRecordEntity.from(
        grip = grip, side = Side.left,
        result = CriticalForceResult(CriticalForceProtocol.standard, criticalForceKg = 5.0, wPrimeKgS = 50.0,
            peakKg = 12.0, endForceKg = null, reps = emptyList(), criticalForceReps = 19..24),
        trace = ByteArray(0), bodyMassKg = null, maxAtTestKg = null, recordedAt = at(day))

    private fun names(
        routines: List<SessionTemplateEntity> = emptyList(),
        maxes: List<MaxRecordEntity> = emptyList(),
        tests: List<CriticalForceRecordEntity> = emptyList(),
        alsoUsed: List<GripPosition> = emptyList(),
    ) = usedExercises(routines, maxes, tests, alsoUsed).map { it.exerciseName }

    @Test fun namesComeFromEveryRecordThatHoldsOneNewestFirstAndOnce() {
        assertEquals(listOf<String?>("Wrist flexion", "Pronation", "Biceps curl"), names(
            routines = listOf(routine(listOf(GripSpec(), exercise("Biceps curl"), exercise("Wrist flexion")), day = 4)),
            maxes = listOf(max(exercise("Wrist flexion"), 1), max(exercise("Wrist flexion"), 6), max(GripSpec(), 9)),
            tests = listOf(test(exercise("Pronation"), 5))))
    }

    @Test fun anEmptyStoreOffersNothing() {
        assertEquals(emptyList(), names(maxes = listOf(max(GripSpec(), 1))))
    }

    /// The routine being edited is not saved yet, so its own names come first.
    @Test fun theRoutineBeingEditedLeads() {
        assertEquals(listOf<String?>("Shoulder press", "Wrist flexion"), names(
            maxes = listOf(max(exercise("Wrist flexion"), 1)),
            alsoUsed = listOf(GripPosition.halfCrimp, exercise("Shoulder press").position)))
    }

    @Test fun twelveNamesAtMost() {
        assertEquals((4..15).reversed().map<Int, String?> { "Exercise $it" },
            names(maxes = (1..15).map { max(exercise("Exercise $it"), it) }))
    }

    /// Another build may have stored a name this one would write differently. It keeps its
    /// chip where it is used, and is not offered as something new.
    @Test fun aNameThatIsNotCleanIsNotOffered() {
        assertEquals(emptyList(), names(maxes = listOf(max(GripSpec(), 1).copy(positionRaw = "~  Wrist  "))))
    }

    /// An exercise measured only over a number of seconds has been used all the same.
    @Test fun theStoreHandsOverTimedMaxesToo() {
        val db = GetAGripDatabase.inMemory(RuntimeEnvironment.getApplication())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val store = TemplateStore(RoomStoreGateway(db), DayClock(), InMemoryRoutineSettings(), RecordingAlarmScheduler(), scope)
            runBlocking {
                db.maxes().upsert(max(exercise("Wrist flexion"), 1, seconds = 7))
                store.syncDerived()
            }
            assertEquals(listOf<String?>("Wrist flexion"), names(maxes = store.newestMaxes.values.toList()))
            assertEquals(emptyMap(), store.currentMaxes, "and it is still no peak max")
        } finally { scope.cancel(); db.close() }
    }

    @Test fun theSharedCalendarsBestPullIsNeverAnExercise() {
        val curl = max(exercise("Biceps curl"), 1, kg = 60.0)
        val crimp = max(GripSpec(), 1, kg = 32.0)
        assertEquals(crimp.grip, heaviestCurrentMax(listOf(curl, crimp))?.grip)
        assertNull(heaviestCurrentMax(listOf(curl)))
    }
}
