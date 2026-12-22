// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import run.nuri.getagrip.ble.ProgressorConnectionState
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.engine.CriticalForceHands
import run.nuri.getagrip.engine.CriticalForceProtocol
import run.nuri.getagrip.engine.CriticalForceResult
import run.nuri.getagrip.engine.FingerSet
import run.nuri.getagrip.engine.GripPosition
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.HandMode
import run.nuri.getagrip.engine.MaxSave
import run.nuri.getagrip.engine.MaxSource
import run.nuri.getagrip.engine.PlanMath
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.engine.TargetBasis
import run.nuri.getagrip.runner.CueSink
import run.nuri.getagrip.runner.SessionServiceController
import run.nuri.getagrip.store.DayClock
import run.nuri.getagrip.store.DeviceStore
import run.nuri.getagrip.store.InMemoryRoutineSettings
import run.nuri.getagrip.store.RecordingAlarmScheduler
import run.nuri.getagrip.store.RoomStoreGateway
import run.nuri.getagrip.store.TemplateStore
import run.nuri.getagrip.ui.criticalforce.CriticalForceSession
import run.nuri.getagrip.ui.criticalforce.CriticalForceStage
import run.nuri.getagrip.ui.criticalforce.CriticalForceTestRequest
import run.nuri.getagrip.ui.maxes.LiveMaxSession
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/// The tests of an exercise of one's own, from the gauge to the target they feed: whole critical
/// force visits and max visits, on one hand, each in turn and both together. What each hand did
/// is known here from the readings alone, and no other grip's number may move.
@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class ExerciseBenchmarksTests {
    private val wrist = GripSpec(position = assertNotNull(GripPosition.exercise("Wrist flexion")))
    private val others = listOf(
        GripSpec(), GripSpec(edgeMM = 15, fingers = FingerSet.frontTwo), GripSpec(position = GripPosition.pinch),
        GripSpec(position = assertNotNull(GripPosition.exercise("Wrist flexion 2"))),
    )

    private val opened = mutableListOf<GetAGripDatabase>()

    @After fun tearDown() { opened.forEach { it.close() } }

    /// Every number a routine could read for these grips.
    private fun numbers(store: TemplateStore, grips: List<GripSpec>): List<Double?> = grips.flatMap { grip ->
        Side.entries.flatMap { side ->
            listOf(null, 5, 7, 10).map { store.maxTable.max(grip.key, side, it) } +
                store.currentCriticalForces.criticalForce(grip.key, side)
        }
    }

    /// A max and a 10 s max on each hand and both, and a critical force test, on every other grip.
    private suspend fun TestScope.seeded(): TemplateStore {
        val db = GetAGripDatabase.inMemory(RuntimeEnvironment.getApplication())
        opened.add(db)
        val store = TemplateStore(RoomStoreGateway(db, UnconfinedTestDispatcher(testScheduler)), DayClock(),
            InMemoryRoutineSettings(), RecordingAlarmScheduler(), CoroutineScope(UnconfinedTestDispatcher()))
        store.syncDerived()
        others.forEachIndexed { index, grip ->
            Side.entries.forEachIndexed { at, side ->
                val kg = 40.0 + index * 10 + at
                assertTrue(store.recordMaxes(listOf(MaxSave(grip, side, kg, MaxSource.manual),
                    MaxSave(grip, side, kg - 5, MaxSource.manual, 10))))
                val result = CriticalForceResult(CriticalForceProtocol.standard, criticalForceKg = kg / 2, wPrimeKgS = 100.0,
                    peakKg = kg, endForceKg = null, reps = emptyList(), criticalForceReps = 19..24)
                assertNotNull(store.recordCriticalForce(result, byteArrayOf(), grip, side, bodyMassKg = null))
            }
        }
        return store
    }

    private class Own(val mean: Double, val peak: Double)

    /// One hand's 24 pulls, 40 readings a second, and the mean and peak the script gave them.
    private fun test(request: CriticalForceTestRequest, device: DeviceStore, clock: FakeClock, floor: Double): Own {
        val start = clock.wall
        val last = mutableListOf<Double>()
        var peak = 0.0
        for (step in 0..238 * 40) {
            val rel = step / 40.0
            val rep = (rel / 10).toInt()
            val into = rel - rep * 10
            val kg = if (rep < 24 && into < 7) floor + 20 * exp(-rep / 5.0) + 0.5 * sin(rel * 9) else 0.0
            clock.wall = start + rel
            device.onTracePoint?.invoke(DeviceStore.TracePoint(kg, clock.wall))
            peak = maxOf(peak, kg)
            if (rep in 18..<24 && into < 7) last += kg
            if (step % 4 == 0) {
                request.session.tick()
                Snapshot.sendApplyNotifications()
            }
        }
        clock.wall += 1.0
        return Own(last.average(), peak)
    }

    /// What a routine asks of each hand at half of everything it can be a share of.
    private fun half(store: TemplateStore, grip: GripSpec, basis: TargetBasis = TargetBasis.max, seconds: Int? = null,
                     mode: HandMode = HandMode.alternateRounds): Map<Side, Double?> = PlanMath.sequence(
        SessionPlan(handMode = mode, sets = listOf(SetPlan(grip = grip, repsPerSide = 1, targetLoPercent = 0.5,
            targetHiPercent = 0.5, targetMaxSeconds = seconds,
            targetBasisRaw = if (basis == TargetBasis.max) null else basis.rawValue))),
        store.maxTable, store.currentCriticalForces).associate { it.side to it.targetBand?.start }

    /// Equal, or both missing.
    private fun close(expected: Double?, actual: Double?, by: Double, at: String = "") =
        assertTrue(abs((expected ?: -1.0) - (actual ?: -1.0)) <= by, "$at: expected $expected, was $actual")

    @Test fun aCriticalForceTestOfAnExerciseFeedsThatHandOfThatExercise() = runTest {
        for ((hands, floors) in listOf(
            CriticalForceHands.Single(Side.left) to mapOf(Side.left to 8.0),
            CriticalForceHands.Single(Side.right) to mapOf(Side.right to 6.0),
            CriticalForceHands.OneAtATime(Side.right) to mapOf(Side.right to 7.0, Side.left to 9.0),
            CriticalForceHands.BothHands to mapOf(Side.both to 15.0),
        )) {
            val store = seeded()
            val before = numbers(store, others)
            val clock = FakeClock()
            val client = RecordingProgressorClient()
            val device = DeviceStore(client, scope = inertScope(), clock = clock)
            client.setState(ProgressorConnectionState.Connected)
            val request = CriticalForceTestRequest(grip = wrist, hands = hands, scope = CoroutineScope(UnconfinedTestDispatcher()),
                newSession = { CriticalForceSession(CoroutineScope(StandardTestDispatcher()), CueSink { }, clock) },
                service = object : SessionServiceController {
                    override fun begin() = Unit
                    override fun end() = Unit
                })
            request.start(device)
            val did = mutableMapOf<Side, Own>()
            for (side in hands.sides) {
                if (request.awaitingNextHand) request.startNextHand(device)
                assertEquals(side, request.side)
                did[side] = test(request, device, clock, floors.getValue(side))
            }
            assertEquals(CriticalForceStage.Result, request.stage)
            assertEquals(hands.sides, request.results.map { it.side })
            val saved = assertNotNull(store.recordCriticalForces(
                request.results.map { TemplateStore.CriticalForceSave(it.side, it.result, it.trace) }, wrist, 70.0,
                request.results.map { MaxSave(wrist, it.side, it.result.peakKg, MaxSource.measured) }))

            assertEquals(before, numbers(store, others), "$hands")
            for (record in saved) {
                val own = did.getValue(record.side)
                assertEquals(wrist, record.grip)
                close(own.mean, record.criticalForceKg, 0.05)
                close(own.peak, record.peakKg, 1e-9)
                assertNull(record.maxAtTestKg, "nothing was on file for the exercise")
            }
            // Each hand's target is its own test, or the one with both hands on it, and never the
            // other's: to the half kilo a target is given in.
            for (basis in listOf(TargetBasis.criticalForce, TargetBasis.max)) {
                fun Own.half() = (if (basis == TargetBasis.max) peak else mean) / 2
                val asked = half(store, wrist, basis)
                for (side in listOf(Side.left, Side.right)) {
                    close((did[side] ?: did[Side.both])?.half(), asked.getValue(side), 0.26, "$hands $basis $side")
                }
                close(did[Side.both]?.half(), half(store, wrist, basis, mode = HandMode.bothHands).getValue(Side.both), 0.26)
            }
        }
    }

    @Test fun aMaxAndATimedMaxOfAnExerciseFeedTheirOwnTargets() = runTest {
        for (together in listOf(false, true)) {
            val store = seeded()
            val before = numbers(store, others)
            var time = 1_000.0
            for (seconds in listOf(0, 10)) {
                val visit = LiveMaxSession(together, if (together) Side.both else Side.left, seconds)
                /// A pull with a spike, held at `kg`: 80 readings a second, then a second and a half off.
                fun pull(kg: Double, held: Double) {
                    for (step in 0 until ((held + 1.5) * 80).toInt()) {
                        val into = step / 80.0
                        visit.receive(DeviceStore.TracePoint(if (into > held) 0.0 else if (into < 0.1) kg + 4 else kg, time))
                        time += 1.0 / 80
                    }
                }
                pull(20.0, 12.0)
                pull(18.0, 12.0)
                pull(30.0, 4.0) // Let go early: a peak, but not ten seconds.
                if (!together) { visit.select(Side.right); pull(16.0, 12.0) }
                assertNotNull(store.recordMaxesWithReceipt(visit.snapshot.results.map {
                    MaxSave(wrist, it.side, it.kg, it.source, it.seconds)
                }))
            }
            assertEquals(before, numbers(store, others))
            val sides = if (together) listOf(Side.both) else listOf(Side.left, Side.right)
            for (side in sides) {
                val peak = assertNotNull(store.maxTable.exact(wrist.key, side))
                assertEquals(if (side == Side.right) 20.0 else 34.0, peak)
                close(if (side == Side.right) 16.04 else 20.04, store.maxTable.exact(wrist.key, side, 10), 0.01)
                assertNull(store.maxTable.max(wrist.key, side, 7))
                val mode = if (together) HandMode.bothHands else HandMode.alternateRounds
                assertEquals(peak / 2, half(store, wrist, mode = mode)[side])
                assertEquals(if (side == Side.right) 8.0 else 10.0, half(store, wrist, seconds = 10, mode = mode)[side])
            }
            assertEquals(sides.size, store.currentMaxes.values.count { it.grip == wrist })
        }
    }

    /// And the other way round: a day of testing a built-in grip leaves the exercise alone.
    @Test fun testingABuiltInGripLeavesTheExerciseAlone() = runTest {
        val store = seeded()
        assertTrue(store.recordMaxes(listOf(MaxSave(wrist, Side.left, 21.0, MaxSource.measured))))
        val before = numbers(store, listOf(wrist) + others.drop(1))
        assertTrue(store.recordMaxes(listOf(MaxSave(GripSpec(), Side.left, 99.0, MaxSource.measured),
            MaxSave(GripSpec(), Side.both, 120.0, MaxSource.measured, 10))))
        assertEquals(before, numbers(store, listOf(wrist) + others.drop(1)))
    }
}
