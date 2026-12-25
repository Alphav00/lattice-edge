package dev.lattice.edge.service

import android.app.Notification
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The out-of-app confirmation prompt used by the notification reply and Val overlay paths. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationsConfirmationTest {
    @Test fun confirmation_notification_shows_the_tool_and_allow_deny_actions() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        Notifications.ensureChannels(ctx)
        val n = Notifications.confirmation(ctx, requestId = 42L, tool = "set_timer", summary = "Start a 30-second timer")

        assertEquals("Allow set_timer?", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("Start a 30-second timer", n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(2, n.actions.size)
        assertEquals("Allow", n.actions[0].title.toString())
        assertEquals("Deny", n.actions[1].title.toString())
    }
}
