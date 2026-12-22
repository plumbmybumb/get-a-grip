// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.engine.SessionKind
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.store.DayClock
import run.nuri.getagrip.store.InMemoryRoutineSettings
import run.nuri.getagrip.store.LocalSettingsStore
import run.nuri.getagrip.store.LocalTemplateStore
import run.nuri.getagrip.store.LogIdentity
import run.nuri.getagrip.store.PlayStoreListing
import run.nuri.getagrip.store.RecordingAlarmScheduler
import run.nuri.getagrip.store.ReviewRequestPolicy
import run.nuri.getagrip.store.RoomStoreGateway
import run.nuri.getagrip.store.SettingsStore
import run.nuri.getagrip.store.TemplateStore
import run.nuri.getagrip.ui.settings.SupportCard
import run.nuri.getagrip.ui.theme.GetAGripTheme
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/// The rating ask, ported from iOS's `ReviewRequestPolicy`: once per device, from the fifth
/// session the RUNNER saved, never for a discarded one, and a permanent Settings row that
/// opens the Play listing.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReviewRequestTests {
    @get:Rule val compose = createComposeRule()
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val opened = mutableListOf<GetAGripDatabase>()

    @After fun tearDown() {
        owner.cancel()
        opened.forEach { it.close() }
    }

    private fun finishWrites() = runBlocking { owner.coroutineContext[Job]!!.children.toList().joinAll() }

    /// Run a store call on the COMPOSITION's own dispatcher and let the test clock drive it —
    /// never `runBlocking` it from the test thread once a composition is live.
    ///
    /// **Why this is not `runBlocking`** (it hung a full `test` run for 55 minutes): the prompt's
    /// `LaunchedEffect` reads `hangSessionCount()`, which takes the gateway's lane and hops to
    /// Room's thread for the query. The lane is released only when that effect RESUMES — on the
    /// composition's dispatcher, which in a Compose test is driven by the test's own scheduler
    /// on this very thread. `runBlocking` here then waits for the same lane inside
    /// `recordSession`, and nothing can ever resume the effect that holds it: a deadlock
    /// whenever the read is still in flight, i.e. by timing. In the app both run as main-thread
    /// coroutines and simply queue on the lane; launching the save in the composition's scope
    /// and waiting with `waitUntil` (which advances that scheduler) gives the test the same
    /// ordering. A lane that stays held now fails in ten seconds instead of hanging.
    private fun <T> onComposition(scope: CoroutineScope, block: suspend () -> T): T {
        val call = scope.async { block() }
        compose.waitUntil(10_000) { call.isCompleted }
        return runBlocking { call.await() }
    }

    private fun store(): TemplateStore {
        val db = GetAGripDatabase.inMemory(context)
        opened.add(db)
        return TemplateStore(
            gateway = RoomStoreGateway(db, UnconfinedTestDispatcher()),
            clock = DayClock(),
            settings = InMemoryRoutineSettings(),
            scheduler = RecordingAlarmScheduler(),
            scope = CoroutineScope(UnconfinedTestDispatcher()),
        )
    }

    private suspend fun TemplateStore.saveRunnerSession() = assertNotNull(
        recordSession(
            plan = SessionPlan(),
            identity = LogIdentity.of(null, SessionPlan(), UUID.randomUUID()),
            reps = emptyList(),
            startedAt = Instant.now(),
            finishedAt = Instant.now(),
            rpe = null,
        ),
    )

    @Test fun asksFromTheFifthSavedSessionOnwardsAndNeverTwice() {
        assertEquals(5, ReviewRequestPolicy.SESSIONS_BEFORE_ASKING)
        assertFalse(ReviewRequestPolicy.shouldAsk(hangSessionsLogged = 0, alreadyAsked = false))
        assertFalse(ReviewRequestPolicy.shouldAsk(hangSessionsLogged = 4, alreadyAsked = false))
        assertTrue(ReviewRequestPolicy.shouldAsk(hangSessionsLogged = 5, alreadyAsked = false))
        // Somebody updating with a long history is asked on their next session, once.
        assertTrue(ReviewRequestPolicy.shouldAsk(hangSessionsLogged = 40, alreadyAsked = false))
        assertFalse(ReviewRequestPolicy.shouldAsk(hangSessionsLogged = 5, alreadyAsked = true))
        assertFalse(ReviewRequestPolicy.shouldAsk(hangSessionsLogged = 400, alreadyAsked = true))
    }

    @Test fun theOnceFlagPersistsAcrossLaunches() {
        val first = SettingsStore(context, owner)
        first.setReviewRequested(false)
        finishWrites()
        assertFalse(SettingsStore(context, owner).reviewRequested, "a fresh install has not asked")
        first.setReviewRequested(true)
        assertTrue(first.reviewRequested)
        finishWrites()
        assertTrue(SettingsStore(context, owner).reviewRequested, "the once-only flag survives a relaunch")
    }

    @Test fun hangSessionCountCountsOnlySessionsTheAppRan() = runBlocking {
        val store = store()
        assertEquals(0, store.hangSessionCount())
        assertEquals(0, store.sessionsSavedThisLaunch)
        assertNotNull(store.recordLoggedSession(SessionKind.climbLimit))
        assertNotNull(store.recordLoggedSession(SessionKind.hangManual))
        assertEquals(0, store.hangSessionCount(), "climbs and hand-logged hangs are not sessions the app ran")
        assertEquals(0, store.sessionsSavedThisLaunch, "only the runner's saves move the counter")
        repeat(5) { store.saveRunnerSession() }
        assertEquals(5, store.hangSessionCount())
        assertEquals(5, store.sessionsSavedThisLaunch)
        assertTrue(ReviewRequestPolicy.shouldAsk(store.hangSessionCount(), alreadyAsked = false))
    }

    /// Store first, web second, and false — never a crash — when the phone has neither.
    @Test fun thePlayListingFallsBackToTheWebThenGivesUp() {
        val id = context.packageName
        assertEquals("market://details?id=$id", PlayStoreListing.marketUri(id))
        assertEquals("https://play.google.com/store/apps/details?id=$id", PlayStoreListing.webUri(id))

        val opened = mutableListOf<String>()
        val noStore = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                if (intent.data?.scheme == "market") throw ActivityNotFoundException()
                opened += intent.dataString!!
            }
        }
        assertTrue(PlayStoreListing.open(noStore))
        assertEquals(listOf(PlayStoreListing.webUri(id)), opened)

        val nothing = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) { throw ActivityNotFoundException() }
        }
        assertFalse(PlayStoreListing.open(nothing))
    }

    @Test fun theSettingsRowOpensThePlayListing() {
        val intents = mutableListOf<Intent>()
        val capturing = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) { intents += intent }
        }
        compose.setContent {
            CompositionLocalProvider(LocalContext provides capturing) {
                GetAGripTheme { SupportCard("Progressor") { null } }
            }
        }
        compose.onNodeWithText("A rating helps other climbers find Get a Grip.")
            .assertExists()
        compose.onNodeWithContentDescription("Rate on Google Play").performClick()
        assertEquals(listOf(PlayStoreListing.marketUri(context.packageName)), intents.map { it.dataString })
        assertEquals(Intent.ACTION_VIEW, intents.single().action)
    }

    /// The whole ask, driven the way the root drives it: a runner opens and closes around each
    /// save. A discarded session never asks; the fifth save does, once; the sixth does not.
    @Test fun thePromptAppearsOnceAfterTheFifthSavedRunnerSession() {
        val templates = store()
        val settings = SettingsStore(context, owner)
        settings.setReviewRequested(false)
        finishWrites()
        var runnerOpen by mutableStateOf(false)
        lateinit var composition: CoroutineScope
        compose.setContent {
            composition = rememberCoroutineScope()
            CompositionLocalProvider(LocalTemplateStore provides templates, LocalSettingsStore provides settings) {
                GetAGripTheme {
                    val review = rememberReviewRequest(runnerOpen)
                    ReviewRequestDialog(review)
                }
            }
        }
        fun session(save: Boolean) {
            compose.runOnIdle { runnerOpen = true }
            compose.waitForIdle()
            if (save) onComposition(composition) { templates.saveRunnerSession() }
            compose.runOnIdle { runnerOpen = false }
            compose.mainClock.advanceTimeBy(REVIEW_PROMPT_DELAY_MILLIS + 100)
            compose.waitForIdle()
        }
        fun prompts() = compose.onAllNodesWithText("Rate Get a Grip").fetchSemanticsNodes().size

        repeat(4) { session(save = true) }
        assertEquals(0, prompts(), "four sessions is not yet five")
        session(save = false)
        assertEquals(0, prompts(), "a discarded session never asks")
        assertFalse(settings.reviewRequested)

        session(save = true)
        compose.waitUntil(5_000) { prompts() == 1 }
        assertTrue(settings.reviewRequested, "the flag is written before the prompt shows")
        compose.onNodeWithText("Not now").performClick()
        compose.waitForIdle()
        assertEquals(0, prompts())

        session(save = true)
        assertEquals(0, prompts(), "never twice")
    }

    /// Somebody else's fifth session is not yours, and the ask stays there for you.
    @Test fun somebodyElseIsNeverAsked() {
        val templates = store()
        runBlocking { repeat(4) { templates.saveRunnerSession() } }
        val settings = SettingsStore(context, owner)
        settings.setReviewRequested(false)
        finishWrites()
        var runnerOpen by mutableStateOf(false)
        lateinit var composition: CoroutineScope
        compose.setContent {
            composition = rememberCoroutineScope()
            CompositionLocalProvider(LocalTemplateStore provides templates, LocalSettingsStore provides settings,
                LocalExtraName provides "Alex") {
                GetAGripTheme { ReviewRequestDialog(rememberReviewRequest(runnerOpen)) }
            }
        }
        compose.runOnIdle { runnerOpen = true }
        compose.waitForIdle()
        onComposition(composition) { templates.saveRunnerSession() }
        compose.runOnIdle { runnerOpen = false }
        compose.mainClock.advanceTimeBy(REVIEW_PROMPT_DELAY_MILLIS + 100)
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText("Rate Get a Grip").fetchSemanticsNodes().size)
        assertFalse(settings.reviewRequested)
    }

    /// The counter is the STORE's. Somebody shown after five saves of their own has not just
    /// saved one, nor has a session they then discard.
    @Test fun changingWhoIsOnScreenIsNotASavedSession() {
        val first = store()
        val second = store()
        runBlocking { repeat(5) { second.saveRunnerSession() } }
        val settings = SettingsStore(context, owner)
        settings.setReviewRequested(false)
        finishWrites()
        var shown by mutableStateOf(first)
        var runnerOpen by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalTemplateStore provides shown, LocalSettingsStore provides settings) {
                GetAGripTheme { ReviewRequestDialog(rememberReviewRequest(runnerOpen)) }
            }
        }
        fun settled() {
            compose.mainClock.advanceTimeBy(REVIEW_PROMPT_DELAY_MILLIS + 100)
            compose.waitForIdle()
            assertFalse(settings.reviewRequested)
        }
        compose.runOnIdle { shown = second }
        settled()
        compose.runOnIdle { runnerOpen = true }
        compose.waitForIdle()
        compose.runOnIdle { runnerOpen = false }
        settled()
    }
}
