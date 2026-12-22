// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.store

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import run.nuri.getagrip.MainActivity
import run.nuri.getagrip.runner.LiveUpdateNotification
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/// Two notifications open the app: a reminder, which is yours, and the live session card,
/// which belongs to whoever is pulling. Neither may open it as the other.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReminderTapTests {
    private val context = RuntimeEnvironment.getApplication()

    private fun reminderCard(): PendingIntent {
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        ReminderReceiver().onReceive(context, Intent(context, ReminderReceiver::class.java)
            .setAction(ReminderAlarms.action)
            .putExtra(ReminderAlarms.extraIdentifier, "doigt.routine.A.r0480")
            .putExtra(ReminderAlarms.extraTitle, "Morning")
            .putExtra(ReminderAlarms.extraBody, "Time to pull")
            .putExtra(ReminderAlarms.extraHour, 8)
            .putExtra(ReminderAlarms.extraMinute, 0))
        val posted = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications
        return assertNotNull(posted.single().contentIntent)
    }

    @Test fun aReminderSaysItIsOneWhicheverCardWasMadeLast() {
        val before = shadowOf(assertNotNull(LiveUpdateNotification.placeholder(context).contentIntent))
        val reminder = shadowOf(reminderCard())
        val after = shadowOf(assertNotNull(LiveUpdateNotification.placeholder(context).contentIntent))

        assertEquals(ReminderAlarms.openAction, reminder.savedIntent.action)
        assertEquals(MainActivity::class.java.name, reminder.savedIntent.component?.className)
        assertNull(before.savedIntent.action)
        assertNull(after.savedIntent.action)
        assertNotEquals(after.requestCode, reminder.requestCode)
    }

    @Test fun onlyATapIsATap() {
        assertTrue(ReminderAlarms.isTap(ReminderAlarms.openAction))
        assertTrue(ReminderAlarms.isTap(ReminderAlarms.openAction, Intent.FLAG_ACTIVITY_NEW_TASK))
        assertFalse(ReminderAlarms.isTap(ReminderAlarms.openAction, Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
        listOf(null, Intent.ACTION_MAIN, Intent.ACTION_VIEW, ReminderAlarms.action)
            .forEach { assertFalse(ReminderAlarms.isTap(it)) }
    }
}
