package dev.lattice.edge.notify

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.lattice.edge.context.AgentLaneState
import dev.lattice.edge.context.JudgeDigest
import dev.lattice.edge.context.JudgeSeverity
import org.junit.After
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
 * Synthetic Robolectric unit tests for [SecretaryLoop.postJudgeDigest] failure paths.
 * Verifies fail-closed Boolean return and receipt gating — never claims live Pixel proof.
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
