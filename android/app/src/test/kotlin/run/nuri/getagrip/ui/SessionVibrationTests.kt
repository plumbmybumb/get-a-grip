// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import run.nuri.getagrip.FakeClock
import run.nuri.getagrip.RecordingProgressorClient
import run.nuri.getagrip.ble.ProgressorConnectionState
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.engine.CriticalForceHands
import run.nuri.getagrip.engine.CriticalForceTest
import run.nuri.getagrip.engine.ForceSample
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.ProgressorEvent
import run.nuri.getagrip.engine.RunnerCue
import run.nuri.getagrip.engine.RunnerEvent
import run.nuri.getagrip.engine.RunnerPhase
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.inertScope
import run.nuri.getagrip.runner.CuePlayer
import run.nuri.getagrip.runner.CueSink
import run.nuri.getagrip.runner.RunnerSession
import run.nuri.getagrip.runner.SessionVibration
import run.nuri.getagrip.store.DayClock
import run.nuri.getagrip.store.DeviceStore
import run.nuri.getagrip.store.LocalDeviceStore
import run.nuri.getagrip.store.LocalPersonSettings
import run.nuri.getagrip.store.LocalSettingsStore
import run.nuri.getagrip.store.LocalTemplateStore
import run.nuri.getagrip.store.ProfileID
import run.nuri.getagrip.store.RecordingAlarmScheduler
import run.nuri.getagrip.store.RoomStoreGateway
import run.nuri.getagrip.store.SettingsStore
import run.nuri.getagrip.store.TemplateStore
import run.nuri.getagrip.store.settingsDataStore
import run.nuri.getagrip.ui.criticalforce.CriticalForceSession
import run.nuri.getagrip.ui.criticalforce.CriticalForceStage
import run.nuri.getagrip.ui.criticalforce.CriticalForceTestRequest
import run.nuri.getagrip.ui.criticalforce.CriticalForceTestScreen
import run.nuri.getagrip.ui.maxes.MaxMeasureScreen
import run.nuri.getagrip.ui.settings.SoundSetting
import run.nuri.getagrip.ui.theme.GetAGripTheme
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/// Settings' Vibration switch: on for every existing install, and off means a session asks
/// the motor for nothing. Every "off" here is run once more with the switch on, so a silence
/// is never a test that was not listening.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-notnight-xhdpi")
class SessionVibrationTests {
    @get:Rule val compose = createComposeRule()

    private val context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val motor = assertNotNull(SessionVibration.motor(context))
    private val clock = FakeClock()
    private val client = RecordingProgressorClient()
    private val device = DeviceStore(client = client, scope = inertScope(), clock = clock)

    @After fun close() {
        SessionVibration.enabled = true
        shadowOf(motor).setHasVibrator(true)
        runBlocking {
            scope.coroutineContext[Job]!!.children.toList().joinAll()
            context.settingsDataStore.edit { it.clear() }
        }
        scope.cancel()
    }

    /// The real player, with the cues that reached the phone's own vibrator counted.
    private inner class Felt : CueSink {
        private val player = CuePlayer(context, level = { 0f })
        val felt = mutableListOf<RunnerCue>()
        val played = mutableListOf<RunnerCue>()

        override fun begin() = player.begin()
        override fun end() = player.end()
        override fun gripChanged() = player.gripChanged()
        override fun play(cue: RunnerCue) {
            motor.cancel()
            player.play(cue)
            played += cue
            if (shadowOf(motor).isVibrating) felt += cue
        }
    }

    /// Everything but the seconds of a countdown nobody is told about.
    private val RunnerCue.isFelt: Boolean
        get() = when (this) {
            is RunnerCue.LeadInTick -> secondsRemaining in 1..3
            is RunnerCue.RestTick -> secondsRemaining in 1..3
            else -> true
        }

    // MARK: - The cues

    /// Every pull of two sets on a gauge, with a slip, a lost link and a skip among them.
    private fun aWholeWorkout(): Felt {
        val cues = Felt().also { it.begin() }
        val clock = FakeClock()
        val session = RunnerSession(
            plan = SessionPlan(sets = listOf(SetPlan(repsPerSide = 2), SetPlan(repsPerSide = 1)),
                holdSeconds = 4, restSeconds = 5, setBreakSeconds = 10, leadInSeconds = 5),
            routineName = "Whole", device = device, scope = inertScope(), clock = clock, cues = cues,
        )
        session.send(RunnerEvent.Start)
        var micros = 0u
        var pulled = 0
        fun step(kg: Double, seconds: Double) {
            repeat((seconds * 80).toInt()) { index ->
                micros += 12_500u
                clock.uptime += 0.0125
                session.send(RunnerEvent.Sample(ForceSample(kg, micros)))
                if (index % 8 == 0) session.tickNow()
            }
        }
        while (!session.isFinished) {
            when (session.snapshot.phase) {
                is RunnerPhase.Armed -> {
                    pulled += 1
                    step(20.0, 1.0)
                    if (pulled == 2) step(0.2, 1.0)
                    if (pulled == 3) {
                        session.send(RunnerEvent.ConnectionLost)
                        session.send(RunnerEvent.ConnectionRestored)
                        session.send(RunnerEvent.SkipRep)
                    }
                }
                is RunnerPhase.Working -> step(20.0, 0.1)
                else -> step(0.2, 0.1)
            }
        }
        cues.end()
        return cues
    }

    @Test fun aWholeWorkoutAsksForNothingWithTheSwitchOff() {
        val on = aWholeWorkout()
        assertEquals(on.played.filter { it.isFelt }, on.felt)
        assertEquals(
            setOf(RunnerCue.LeadInTick::class, RunnerCue.Armed::class, RunnerCue.RepStarted::class,
                RunnerCue.RepHalfway::class, RunnerCue.RepEnded::class, RunnerCue.RestTick::class,
                RunnerCue.SetCompleted::class, RunnerCue.SessionCompleted::class,
                RunnerCue.DropoutWarning::class, RunnerCue.ConnectionLost::class),
            on.felt.map { it::class }.toSet(),
        )

        SessionVibration.enabled = false
        val off = aWholeWorkout()
        assertEquals(on.played, off.played)
        assertEquals(emptyList(), off.felt)
    }

    /// All 24 pulls, through the session that plays them.
    private fun aWholeCriticalForceTest(): Felt {
        val cues = Felt().also { it.begin() }
        val clock = FakeClock()
        val session = CriticalForceSession(CoroutineScope(StandardTestDispatcher()), cues, clock)
        session.arm()
        for (step in 0 until 24 * 10 * 20) {
            val seconds = step / 20.0
            clock.wall = 1_000.0 + seconds
            session.receive(if (seconds % 10 < 7) 20.0 else 0.0, clock.wall)
            session.tick()
        }
        assertEquals(CriticalForceTest.Phase.Finished, session.phase)
        session.end()
        cues.end()
        return cues
    }

    @Test fun aWholeCriticalForceTestAsksForNothingWithTheSwitchOff() {
        // 24 pulls, 24 bells, two counted seconds in each of the 23 rests, and the end.
        assertEquals(24 + 24 + 23 * 2 + 1, aWholeCriticalForceTest().felt.size)
        SessionVibration.enabled = false
        assertEquals(emptyList(), aWholeCriticalForceTest().felt)
    }

    // MARK: - The screens

    private val ticks = mutableListOf<HapticFeedbackType>()

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        val hand = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { ticks += hapticFeedbackType }
        }
        GetAGripTheme {
            CompositionLocalProvider(LocalHapticFeedback provides hand, LocalDeviceStore provides device) { content() }
        }
    }

    private fun heardSince(action: () -> Unit): List<HapticFeedbackType> {
        ticks.clear()
        action()
        compose.waitForIdle()
        return ticks.toList()
    }

    private var sample = 0

    private fun pull(kg: Double) = compose.runOnIdle {
        // On the edge, then long enough off it for the pull to be logged.
        List(94) { if (it < 4) kg else 0.2 }.forEach {
            sample += 1
            clock.uptime = 10.0 + sample / 80.0
            clock.wall = 1_000.0 + sample / 80.0
            client.emit(ProgressorEvent.Sample(ForceSample(it, (sample * 12_500).toUInt())))
        }
    }

    /// The best of a visit is the only thing it says by itself; a hand answers its own tap.
    @Test fun aMaxTestAsksForNothingWithTheSwitchOffAndItsButtonsStillAnswer() {
        client.setState(ProgressorConnectionState.Connected)
        show { MaxMeasureScreen(GripSpec(), onSave = { null }, onClose = {}, savedMax = { null }) }
        assertEquals(listOf(HapticFeedbackType.LongPress), heardSince { pull(30.0) })
        assertEquals(listOf(HapticFeedbackType.LongPress), heardSince { pull(34.0) })

        SessionVibration.enabled = false
        assertEquals(emptyList(), heardSince { pull(38.0) })
        assertEquals(listOf(HapticFeedbackType.TextHandleMove),
            heardSince { compose.onNodeWithTag("max.measure.right").performClick() })
        assertEquals(emptyList(), heardSince { pull(40.0) })
    }

    private fun startACriticalForceTest() {
        client.setState(ProgressorConnectionState.Connected)
        val db = GetAGripDatabase.inMemory(context)
        val settings = SettingsStore(context, scope)
        val store = TemplateStore(RoomStoreGateway(db), DayClock(), settings, RecordingAlarmScheduler(), scope)
        val request = CriticalForceTestRequest(GripSpec(), CriticalForceHands.Single(Side.left), scope,
            newSession = { CriticalForceSession(CoroutineScope(StandardTestDispatcher()), { }, clock) })
        show {
            CompositionLocalProvider(LocalTemplateStore provides store,
                LocalPersonSettings provides settings.forProfile(ProfileID.own), LocalSettingsStore provides settings) {
                CriticalForceTestScreen(request, onClose = {})
            }
        }
        compose.onNodeWithTag("cf.start").performClick()
        compose.waitForIdle()
        assertEquals(CriticalForceStage.Testing, request.stage)
        compose.runOnIdle { request.teardown() }
        db.close()
    }

    @Test fun startingACriticalForceTestIsFelt() {
        startACriticalForceTest()
        assertEquals(listOf(HapticFeedbackType.LongPress), ticks.toList())
    }

    @Test fun startingACriticalForceTestAsksForNothingWithTheSwitchOff() {
        runBlocking { context.settingsDataStore.edit { it[booleanPreferencesKey("sessionVibrationEnabled")] = false } }
        startACriticalForceTest()
        assertEquals(emptyList(), ticks.toList())
    }

    // MARK: - The switch

    @Test fun theSwitchIsOnAndItsChoiceSurvivesARelaunch() {
        val settings = SettingsStore(context, scope)
        assertTrue(settings.sessionVibrationEnabled)
        assertTrue(SessionVibration.enabled)
        show { SoundSetting(settings) }
        compose.onNodeWithTag("settings.vibration").assertIsOn().performClick()
        compose.onNodeWithTag("settings.vibration").assertIsOff()
        compose.onNodeWithTag("settings.cueSound").assertIsOn()
        assertFalse(SessionVibration.enabled)

        runBlocking { scope.coroutineContext[Job]!!.children.toList().joinAll() }
        val stored = runBlocking { context.settingsDataStore.data.first() }
        assertEquals(false, stored[booleanPreferencesKey("sessionVibrationEnabled")])
        SessionVibration.enabled = true
        assertFalse(SettingsStore(context, scope).sessionVibrationEnabled)
        assertFalse(SessionVibration.enabled, "loaded for the players before a session can start")
    }

    @Test fun theSwitchIsHiddenWithNoMotor() {
        shadowOf(motor).setHasVibrator(false)
        show { SoundSetting(SettingsStore(context, scope)) }
        compose.onNodeWithTag("settings.cueSound").assertIsOn()
        compose.onNodeWithTag("settings.vibration").assertDoesNotExist()
    }
}
