// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.runner

import android.app.Notification
import android.app.NotificationManager
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.Side
import kotlin.test.assertEquals
import kotlin.test.assertSame

/// **The push filter**: everything the card draws posts a new one, and a clock that only drifted
/// does not.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidActivityPublisherTests {
    private val context = RuntimeEnvironment.getApplication()
    private val publisher = AndroidActivityPublisher(context)

    @After fun end() = publisher.end()

    private fun card(): Notification =
        shadowOf(context.getSystemService(NotificationManager::class.java))
            .getNotification(LiveUpdateNotification.NOTIFICATION_ID)

    @Test fun theSwitchAndTheRepTotalEachPostANewCardAndADriftingClockDoesNot() {
        val deadline = System.currentTimeMillis() + 60_000
        val resting = SessionActivityState(grip = GripSpec(20), side = Side.right, phase = SessionActivityPhase.resting,
            setNumber = 1, repPosition = 1, repTotal = 6, endsAtEpochMillis = deadline)
        publisher.start("Filter", plannedReps = 24, setCount = 2, state = resting)
        val first = card()
        assertEquals("Rest", first.extras.getString(Notification.EXTRA_TITLE))
        // Opened, the card carries the whole line, however long.
        assertEquals(first.extras.getString(Notification.EXTRA_TEXT), first.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
        publisher.update(resting.copy(endsAtEpochMillis = deadline + 40))
        assertSame(first, card())

        publisher.update(resting.copy(phase = SessionActivityPhase.switching))
        assertEquals("Switch hands", card().extras.getString(Notification.EXTRA_TITLE))

        publisher.update(resting.copy(phase = SessionActivityPhase.switching, repTotal = 4))
        assertEquals("Set 1 of 2 · Rep 1 of 4", card().extras.getString(Notification.EXTRA_SUB_TEXT))
    }
}
