// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.runner

import run.nuri.getagrip.FakeClock
import run.nuri.getagrip.RecordingProgressorClient
import run.nuri.getagrip.ble.ProgressorConnectionState
import run.nuri.getagrip.ble.StreamStartCause
import run.nuri.getagrip.engine.ForceSample
import run.nuri.getagrip.engine.HandMode
import run.nuri.getagrip.engine.RunnerEvent
import run.nuri.getagrip.engine.RunnerPhase
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.inertScope
import run.nuri.getagrip.store.DeviceStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RunnerActivityLifecycleTests {
    private class ActivityRecorder : ActivityPublisher {
        override var isRunning = false
        var starts = 0
        var ends = 0
        val states = mutableListOf<SessionActivityState>()
        override fun start(routineName: String, plannedReps: Int, setCount: Int, state: SessionActivityState) {
            starts++
            isRunning = true
            states += state
        }
        override fun update(state: SessionActivityState) { states += state }
        override fun end() {
            if (!isRunning) return
            isRunning = false
            ends++
        }
    }
    private class ServiceRecorder : SessionServiceController {
        var starts = 0
        var ends = 0
        override fun begin() { starts++ }
        override fun end() { ends++ }
    }

    @Test fun notificationDeadlineRetainsFractionalRestOnResume() {
        val clock = FakeClock(uptime = 226.004)
        val client = RecordingProgressorClient()
        val device = DeviceStore(client, scope = inertScope(), clock = clock)
        client.setState(ProgressorConnectionState.Connected)
        val activity = ActivityRecorder()
        val session = RunnerSession(
            plan = SessionPlan(sets = listOf(SetPlan(repsPerSide = 2)),
                handMode = HandMode.bothHands, restSeconds = 30, leadInSeconds = 0),
            routineName = "Fractional rest", device = device, scope = inertScope(), clock = clock,
            activity = activity, service = ServiceRecorder(),
        )
        session.begin()
        session.send(RunnerEvent.SkipRep)
        clock.uptime += 0.25
        session.tickNow()
        session.send(RunnerEvent.Pause)
        clock.uptime += 10
        session.tickNow()
        val before = System.currentTimeMillis()
        session.send(RunnerEvent.Resume)
        val after = System.currentTimeMillis()
        val deadline = activity.states.last().endsAtEpochMillis!!
        assertTrue(deadline in (before + 29_749)..(after + 29_750),
            "The notification resumes 29.75 s of rest, not the displayed 30")
        session.end()
    }

    @Test fun releaseRestPauseAndFinishPublishTheirActualLifecycle() {
        val client = RecordingProgressorClient()
        val device = DeviceStore(client, scope = inertScope(), clock = FakeClock())
        client.setState(ProgressorConnectionState.Connected)
        val activity = ActivityRecorder()
        val service = ServiceRecorder()
        val session = RunnerSession(
            plan = SessionPlan(sets = listOf(SetPlan(repsPerSide = 2)), handMode = HandMode.bothHands,
                holdSeconds = 1, restSeconds = 20, leadInSeconds = 0, waitForReleaseBeforeRest = true),
            routineName = "Activity lifecycle", device = device, scope = inertScope(), clock = FakeClock(),
            activity = activity, service = service,
        )
        session.begin()
        for (index in 1..120) session.send(RunnerEvent.Sample(ForceSample(10.0, (index * 12_500).toUInt())))
        assertTrue(session.snapshot.phase is RunnerPhase.Releasing)
        assertEquals(SessionActivityPhase.releasing, activity.states.last().phase)
        assertNull(activity.states.last().endsAtEpochMillis)
        session.send(RunnerEvent.Pause)
        assertEquals(SessionActivityPhase.paused, activity.states.last().phase)
        assertNull(activity.states.last().endsAtEpochMillis)
        session.send(RunnerEvent.Resume)
        for (index in 121..160) session.send(RunnerEvent.Sample(ForceSample(0.0, (index * 12_500).toUInt())))
        assertEquals(SessionActivityPhase.resting, activity.states.last().phase)
        assertTrue(activity.states.last().endsAtEpochMillis!! - System.currentTimeMillis() > 18_000)
        val published = activity.states.size
        session.send(RunnerEvent.Abort)
        assertEquals(1, activity.ends, "the live card ends on the summary, before save/discard")
        // The SERVICE outlives the finish now: it keeps the process — and the unsaved
        // session — alive under a "session done" card until the summary is resolved.
        assertEquals(0, service.ends, "the service waits for Save or Discard")
        assertEquals(published, activity.states.size, "Finish must not publish a phantom rest")

        val commands = client.commands.size
        session.startIfReady(StreamStartCause.foreground)
        session.connectionChanged(true)
        session.wakeStream()
        session.tickNow()
        assertEquals(commands, client.commands.size)
        assertEquals(1, activity.starts)
        assertEquals(1, service.starts)
        assertEquals(published, activity.states.size)
        session.end()
        assertEquals(1, activity.ends)
        assertEquals(1, service.ends)
    }
    /// A routine that rests after both hands, with no gauge: hold, a 5 s switch, hold, rest.
    @Test fun theSwitchIsPushedOnceWithItsClockTheNextHandAndTheRepInItsSet() {
        val clock = FakeClock()
        val activity = ActivityRecorder()
        val session = RunnerSession(
            plan = SessionPlan(sets = listOf(SetPlan(repsPerSide = 6)), handMode = HandMode.alternateRounds,
                holdSeconds = 10, restSeconds = 20, leadInSeconds = 0),
            routineName = "Switch", device = DeviceStore(RecordingProgressorClient(), scope = inertScope(), clock = clock),
            scope = inertScope(), clock = clock, timerOnly = true, activity = activity, service = ServiceRecorder(),
        )
        session.begin()
        fun run(seconds: Double) = repeat((seconds * 10).toInt()) { clock.uptime += 0.1; session.tickNow() }
        run(12.0)
        val switching = activity.states.filter { it.phase == SessionActivityPhase.switching }
        assertEquals(1, switching.size, "a clock that drifts is not a new state")
        with(switching.single()) {
            assertEquals(Side.right, side)
            assertEquals(1 to 6, repPosition to repTotal)
            assertTrue(endsAtEpochMillis!! - System.currentTimeMillis() in 4_000..5_100)
        }
        run(14.0)
        with(activity.states.last()) {
            assertEquals(SessionActivityPhase.resting, phase)
            assertEquals(Side.left, side)
            assertEquals(2 to 6, repPosition to repTotal)
        }
        session.end()
    }
}
