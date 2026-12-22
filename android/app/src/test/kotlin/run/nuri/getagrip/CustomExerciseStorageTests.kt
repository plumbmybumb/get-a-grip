// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip

import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import run.nuri.getagrip.data.CriticalForceRecordEntity
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.data.MaxRecordEntity
import run.nuri.getagrip.data.SessionTemplateEntity
import run.nuri.getagrip.data.WorkoutLogEntity
import run.nuri.getagrip.engine.CriticalForceProtocol
import run.nuri.getagrip.engine.CriticalForceResult
import run.nuri.getagrip.engine.DayStamp
import run.nuri.getagrip.engine.GripPosition
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.MaxSource
import run.nuri.getagrip.engine.PlanMath
import run.nuri.getagrip.engine.RepOutcome
import run.nuri.getagrip.engine.RepSummary
import run.nuri.getagrip.engine.RoutineDraft
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.engine.Side
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/// An exercise somebody named, through every table: the key joins a pull to its max, so it
/// must come back the same from each of them, and from a row an older build wrote.
///
/// The twin of `CustomExerciseStorageTests` in Tests/CustomExerciseTests.swift.
@RunWith(RobolectricTestRunner::class)
class CustomExerciseStorageTests {
    private val wrist = GripSpec(position = GripPosition.exercise("Fl\u00E9chisseurs / 2")!!)
    private val key = "20||~Fl\u00E9chisseurs / 2"
    private val db = GetAGripDatabase.inMemory(RuntimeEnvironment.getApplication())
    private val at = Instant.ofEpochSecond(1_790_000_000)

    @After
    fun close() = db.close()

    @Test
    fun aRoutineKeepsTheKey() = runTest {
        val draft = RoutineDraft().let { d ->
            d.copy(plan = d.plan.copy(sets = listOf(SetPlan(grip = wrist, repsPerSide = 4)))).normalized
        }
        val row = SessionTemplateEntity.from(draft, sortIndex = 0)
        db.routines().upsert(row)
        val stored = db.routines().all().single()
        assertEquals(listOf(key), stored.plan.sets.map { it.grip.key })
        assertEquals(wrist, PlanMath.sequence(stored.plan.executable).first().grip)

        val older = row.copy(setsData = row.setsData.replace("\"fingers\":\"\"", "\"fingers\":\"IMRL\""))
        assertNotEquals(row.setsData, older.setsData)
        db.routines().upsert(older)
        assertEquals(listOf(key), db.routines().all().single().plan.sets.map { it.grip.key })
    }

    @Test
    fun aWorkoutKeepsTheKey() = runTest {
        val rep = RepSummary(
            setIndex = 0, repIndex = 0, side = Side.left, grip = wrist, targetSeconds = 10,
            heldSeconds = 10.0, peakKg = 12.0, avgKg = 11.0, outcome = RepOutcome.completed,
        )
        db.logs().upsert(
            WorkoutLogEntity.from(
                plan = SessionPlan(sets = listOf(SetPlan(grip = wrist))), templateID = null, templateName = "",
                sessionsPerDayTarget = 1, reps = listOf(rep), startedAt = at, finishedAt = at, day = DayStamp(20_000),
            ),
        )
        val stored = db.logs().all().single()
        assertEquals(listOf(key), stored.reps.map { it.grip.key })
        assertEquals(listOf(key), stored.plan?.sets?.map { it.grip.key })
    }

    @Test
    fun aMaxKeepsTheKeyAlsoWhenAnOlderBuildWroteItsRow() = runTest {
        val row = MaxRecordEntity.from(wrist, 20.0, MaxSource.measured, Side.left, recordedAt = at)
        assertEquals("", row.fingersRaw)
        db.maxes().upsert(row)
        assertEquals("$key|left", db.maxes().all().single().maxKey)

        // Read as four fingers, then written back, there after an edit of the edge.
        for ((fingers, edge) in listOf("IMRL" to 20, "IMRL" to 35, "IMT" to 20)) {
            db.maxes().upsert(row.copy(fingersRaw = fingers, edgeMM = edge))
            val read = db.maxes().all().single()
            assertEquals(fingers, read.fingersRaw, "the row itself is left alone")
            assertEquals(wrist, read.grip)
            assertEquals("$key|left", read.maxKey)
        }
    }

    @Test
    fun aCriticalForceTestKeepsTheKeyAlsoWhenAnOlderBuildWroteItsRow() = runTest {
        val result = CriticalForceResult(
            protocolUsed = CriticalForceProtocol.standard, criticalForceKg = 9.0, wPrimeKgS = 400.0,
            peakKg = 19.0, endForceKg = null, reps = emptyList(), criticalForceReps = 19..24,
        )
        val row = CriticalForceRecordEntity.from(
            wrist, Side.right, result, ByteArray(0), bodyMassKg = null, maxAtTestKg = null, recordedAt = at,
        )
        for (stored in listOf(row, row.copy(fingersRaw = "IMRL", edgeMM = 15))) {
            db.criticalForce().upsert(stored)
            assertEquals("$key|right", db.criticalForce().all().single().testKey)
        }
    }
}
