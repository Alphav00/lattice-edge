package dev.lattice.edge.notify

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.lattice.edge.context.AgentLaneState
import dev.lattice.edge.context.JudgeDigest
import dev.lattice.edge.context.JudgeSeverity
import dev.lattice.edge.service.Notifications
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Synthetic Robolectric unit tests for [SecretaryLoop.postJudgeDigest] guard logic and failure paths.
 * Note: ShadowNotificationManager does not drop blocked notifications, so these tests verify
 * SecretaryLoop's explicit fail-closed guards directly. Never claims live Pixel proof.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecretaryPostJudgeDigestRobolectricTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        SecretaryLoop.resetTestHooks()
    }

    @After
    fun tearDown() {
        SecretaryLoop.resetTestHooks()
    }

    private fun sampleDigestWithDecision(nowMs: Long): JudgeDigest =
        SecretaryLoop.recordAgentPulse(
            agentId = "synthetic_thread_post_check",
            displayName = "Synthetic Sender",
            summary = "Synthetic draft reply for unit test.",
            nowMs = nowMs,
            reportedState = AgentLaneState.NEEDS_JUDGE,
            needsJudgeAction = true,
            actionKey = "synthetic_thread_post_check",
            actionText = "Synthetic draft reply for unit test.",
            actionPkg = "com.example.synthetic",
            severity = JudgeSeverity.P2_REVIEW,
            downstreamBlockedCount = 0,
            progressToken = "SYNTHETIC:1",
        )

    @Test
    fun missingPostNotificationsPermission_returnsFalse_andProofRemainsInvalid() {
        val nowMs = System.currentTimeMillis()
        val digest = sampleDigestWithDecision(nowMs)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(nm).setNotificationsEnabled(true)

        val posted = SecretaryLoop.postJudgeDigest(app, digest)
        assertFalse("Expected false when POST_NOTIFICATIONS is denied", posted)
        assertNull("Expected no live draft timestamp recorded", SecretaryLoop.lastLiveNotificationDraftAtMs)
        assertFalse(
            "Expected proof invalid when post returned false",
            SecretaryLoop.isLiveNotificationProofValid("abc1234", nowMs),
        )
    }

    @Test
    fun notificationsDisabled_returnsFalse_evenWithPermissionGranted() {
        val nowMs = System.currentTimeMillis()
        val digest = sampleDigestWithDecision(nowMs)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(nm).setNotificationsEnabled(false)

        val posted = SecretaryLoop.postJudgeDigest(app, digest)
        assertFalse("Expected false when notifications are disabled", posted)
        assertNull("Expected no live draft timestamp recorded", SecretaryLoop.lastLiveNotificationDraftAtMs)
        assertFalse(
            "Expected proof invalid when notifications are disabled",
            SecretaryLoop.isLiveNotificationProofValid("abc1234", nowMs),
        )
    }

    @Test
    @Config(sdk = [31])
    fun apiBelow33_notificationsDisabled_returnsFalse_andProofRemainsInvalid() {
        val nowMs = System.currentTimeMillis()
        val digest = sampleDigestWithDecision(nowMs)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(nm).setNotificationsEnabled(false)

        val posted = SecretaryLoop.postJudgeDigest(app, digest)
        assertFalse("Expected false on API 31 when notifications are disabled", posted)
        assertFalse(
            "Expected proof invalid on API 31 when notifications are disabled",
            SecretaryLoop.isLiveNotificationProofValid("abc1234", nowMs),
        )
    }

    @Test
    fun channelImportanceNone_returnsFalse_andProofRemainsInvalid() {
        val nowMs = System.currentTimeMillis()
        val digest = sampleDigestWithDecision(nowMs)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(nm).setNotificationsEnabled(true)
        val blockedChannel = NotificationChannel(
            Notifications.CH_ALERTS,
            "Alerts",
            NotificationManager.IMPORTANCE_NONE,
        )
        nm.createNotificationChannel(blockedChannel)

        val posted = SecretaryLoop.postJudgeDigest(app, digest)
        assertFalse("Expected false when CH_ALERTS importance is IMPORTANCE_NONE", posted)
        assertFalse(
            "Expected proof invalid when CH_ALERTS importance is IMPORTANCE_NONE",
            SecretaryLoop.isLiveNotificationProofValid("abc1234", nowMs),
        )
    }

    @Test
    fun channelGroupBlocked_returnsFalse_andProofRemainsInvalid() {
        val nowMs = System.currentTimeMillis()
        val digest = sampleDigestWithDecision(nowMs)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(nm).setNotificationsEnabled(true)
        val group = NotificationChannelGroup("synthetic_alerts_group", "Synthetic Alerts Group")
        group.javaClass.getDeclaredMethod("setBlocked", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(group, true)
        assertTrue("Synthetic test precondition: group must be blocked", group.isBlocked)
        nm.createNotificationChannelGroup(group)
        val channel = NotificationChannel(
            Notifications.CH_ALERTS,
            "Alerts",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            this.group = "synthetic_alerts_group"
        }
        nm.createNotificationChannel(channel)

        val posted = SecretaryLoop.postJudgeDigest(app, digest)
        assertFalse("Expected false when CH_ALERTS notification channel group is blocked", posted)
        assertFalse(
            "Expected proof invalid when CH_ALERTS channel group is blocked",
            SecretaryLoop.isLiveNotificationProofValid("abc1234", nowMs),
        )
    }

    @Test
    fun notifyThrowingSecurityException_returnsFalse_andReceiptPostedOkIsFalse() {
        val nowMs = System.currentTimeMillis()
        val buildSha = "deadbeef1234"
        val digest = sampleDigestWithDecision(nowMs)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(nm).setNotificationsEnabled(true)
        SecretaryLoop.notifyPoster = { _, _, _ ->
            throw SecurityException("Synthetic notify blocked")
        }

        val posted = SecretaryLoop.postJudgeDigest(app, digest)
        assertFalse("Expected false when notify throws SecurityException", posted)

        val receipt = SecretaryLoop.LiveNotificationDraftReceipt(
            atMs = nowMs,
            pkg = "com.example.synthetic",
            buildSha = buildSha,
            postedOk = posted,
        )
        SecretaryLoop.setLastLiveNotificationReceiptForTest(receipt)
        assertFalse(receipt.postedOk)
        assertNull(SecretaryLoop.lastLiveNotificationDraftAtMs)
        assertNull(SecretaryLoop.lastLiveNotificationDraftPkg)
        assertFalse(SecretaryLoop.isLiveNotificationProofValid(buildSha, nowMs))
    }

    @Test
    fun notifyThrowingGenericThrowable_returnsFalse_andProofRemainsInvalid() {
        val nowMs = System.currentTimeMillis()
        val buildSha = "deadbeef1234"
        val digest = sampleDigestWithDecision(nowMs)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(nm).setNotificationsEnabled(true)
        SecretaryLoop.notifyPoster = { _, _, _ ->
            throw IllegalStateException("Synthetic generic notify failure")
        }

        val posted = SecretaryLoop.postJudgeDigest(app, digest)
        assertFalse("Expected false when notify throws generic Throwable", posted)

        val receipt = SecretaryLoop.LiveNotificationDraftReceipt(
            atMs = nowMs,
            pkg = "com.example.synthetic",
            buildSha = buildSha,
            postedOk = posted,
        )
        SecretaryLoop.setLastLiveNotificationReceiptForTest(receipt)
        assertFalse(receipt.postedOk)
        assertFalse(SecretaryLoop.isLiveNotificationProofValid(buildSha, nowMs))
    }

    @Test(expected = CancellationException::class)
    fun notifyThrowingCancellationException_isRethrown() {
        val nowMs = System.currentTimeMillis()
        val digest = sampleDigestWithDecision(nowMs)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(nm).setNotificationsEnabled(true)
        SecretaryLoop.notifyPoster = { _, _, _ ->
            throw CancellationException("Synthetic cancellation")
        }

        SecretaryLoop.postJudgeDigest(app, digest)
    }

    @Test
    fun failedReceiptOverwritesPriorSuccess_atomicallyClearingDerivedFields() {
        val nowMs = System.currentTimeMillis()
        val buildSha = "deadbeef1234"
        SecretaryLoop.setLastLiveNotificationReceiptForTest(
            SecretaryLoop.LiveNotificationDraftReceipt(
                atMs = nowMs - 1_000L,
                pkg = "com.example.old",
                buildSha = buildSha,
                postedOk = true,
            ),
        )
        assertEquals(nowMs - 1_000L, SecretaryLoop.lastLiveNotificationDraftAtMs)
        assertEquals("com.example.old", SecretaryLoop.lastLiveNotificationDraftPkg)

        SecretaryLoop.setLastLiveNotificationReceiptForTest(
            SecretaryLoop.LiveNotificationDraftReceipt(
                atMs = nowMs,
                pkg = "com.example.new",
                buildSha = buildSha,
                postedOk = false,
            ),
        )
        assertNull("Failed receipt must not leave stale AtMs", SecretaryLoop.lastLiveNotificationDraftAtMs)
        assertNull("Failed receipt must not leave stale Pkg", SecretaryLoop.lastLiveNotificationDraftPkg)
        assertFalse(SecretaryLoop.isLiveNotificationProofValid(buildSha, nowMs))
    }

    @Test
    fun permissionGrantedEnabledAndNotifySucceeds_returnsTrue_syntheticOnly() {
        val nowMs = System.currentTimeMillis()
        val digest = sampleDigestWithDecision(nowMs)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(nm).setNotificationsEnabled(true)
        var invoked = false
        SecretaryLoop.notifyPoster = { _, _, _ -> invoked = true }

        val posted = SecretaryLoop.postJudgeDigest(app, digest)
        assertTrue("Synthetic notify hook should return true when permitted and enabled", posted)
        assertTrue(invoked)
    }
}
