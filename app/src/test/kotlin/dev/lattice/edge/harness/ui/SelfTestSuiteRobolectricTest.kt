package dev.lattice.edge.harness.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.lattice.edge.context.SecretaryDeliveryMode
import dev.lattice.edge.harness.RunnerSelfChecks
import dev.lattice.edge.notify.SecretaryLoop
import dev.lattice.edge.ui.TAB_HUB
import dev.lattice.edge.ui.TAB_STATUS
import dev.lattice.edge.ui.TAB_TESTS
import dev.lattice.edge.ui.clampDockTab
import dev.lattice.edge.ui.visibleDockTabs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * JVM-executed Robolectric Compose UI-driving tests for [SelfTestSuiteScreen] and dock tab gating.
 * Unlike androidTest/SelfTestScreenTest.kt (which CI only compiles via assembleDebugAndroidTest),
 * these tests actually execute during :app:testDebugUnitTest in CI.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1000dp-h3000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SelfTestSuiteRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun displaysHonestTitle_preRunFailureConditions_andNotRunState() {
        composeRule.setContent {
            MaterialTheme {
                SelfTestSuiteScreen()
            }
        }

        composeRule.onNodeWithText("Component Self-Checks (No ADB)").assertIsDisplayed()
        composeRule.onNodeWithText("Copy All Receipts + Registry").assertIsDisplayed()

        assertTrue(
            composeRule.onAllNodesWithText("Regression Test Suite", substring = true)
                .fetchSemanticsNodes()
                .isEmpty(),
        )

        RunnerSelfChecks.specs.forEach { spec ->
            composeRule.onNodeWithText(spec.title)
                .performScrollTo()
                .assertIsDisplayed()
            composeRule.onNodeWithText("Failure condition: ${spec.failureCondition}")
                .performScrollTo()
                .assertIsDisplayed()
        }

        val notRunCount = composeRule.onAllNodesWithText("NOT RUN")
            .fetchSemanticsNodes()
            .size
        assertTrue("Expected at least 1 NOT RUN label before tapping Run", notRunCount >= 1)
    }

    @Test
    fun clickingRunButtons_rendersHonestStatuses_andReceiptControls() {
        composeRule.setContent {
            MaterialTheme {
                SelfTestSuiteScreen()
            }
        }

        // 1. Embedder check remains SYNTHETIC_FALLBACK (never PASS).
        composeRule.onNodeWithText("Run: ${RunnerSelfChecks.EMBEDDER_SPEC.title}")
            .performScrollTo()
            .performClick()
        composeRule.onNode(hasText("SYNTHETIC_FALLBACK [", substring = true))
            .performScrollTo()
            .assertIsDisplayed()

        // 2. Secretary check remains fail-closed UNTESTED without live proof.
        composeRule.onNodeWithText("Run: ${RunnerSelfChecks.SECRETARY_SPEC.title}")
            .performScrollTo()
            .performClick()
        composeRule.onNode(hasText("UNTESTED [", substring = true))
            .performScrollTo()
            .assertIsDisplayed()

        // 3. Placeholder component gate check executes and exposes Copy Receipt.
        composeRule.onNodeWithText("Run: ${RunnerSelfChecks.PLACEHOLDER_SPEC.title}")
            .performScrollTo()
            .performClick()
        assertTrue(
            composeRule.onAllNodesWithText("REAL GATE CHECK", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )

        // 4. Thermal gate check runs and renders receipt metadata line.
        composeRule.onNodeWithText("Run: ${RunnerSelfChecks.THERMAL_SPEC.title}")
            .performScrollTo()
            .performClick()
        assertTrue(
            composeRule.onAllNodesWithText("sha=", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )

        val copyReceiptCount = composeRule.onAllNodesWithText("Copy Receipt")
            .fetchSemanticsNodes()
            .size
        assertTrue("Expected Copy Receipt buttons after running checks", copyReceiptCount >= 4)

        composeRule.onNodeWithText("Copy Coverage Registry")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        composeRule.onNodeWithText("Copy All Receipts + Registry")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
    }

    @Test
    fun boardTelemetryHandshake_andSecretaryLiveModelDisplay() {
        composeRule.setContent {
            MaterialTheme {
                SelfTestSuiteScreen(hasLiveModel = true)
            }
        }

        // Secretary diagnostic shows wired hasLiveModel=true while remaining fail-closed UNTESTED.
        composeRule.onNode(hasText("hasLiveModel=true", substring = true))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("Run: ${RunnerSelfChecks.SECRETARY_SPEC.title}")
            .performScrollTo()
            .performClick()
        composeRule.onNode(hasText("UNTESTED [", substring = true))
            .performScrollTo()
            .assertIsDisplayed()

        // Board loopback telemetry starts DISCONNECTED, connects with seq=1 keyframe=1,
        // and reconnects with seq=2 keyframe=2.
        composeRule.onNodeWithText("Board Loopback Telemetry")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("state=DISCONNECTED | seq=0 | keyframes=0")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithText("Connect Loopback")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithText("state=CONNECTED | seq=1 | keyframes=1")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithText("Reconnect Loopback")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithText("state=CONNECTED | seq=2 | keyframes=2")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun secretaryProofReceiptGate_unitLogicAndUiStayFailClosedInSyntheticTest() {
        SecretaryLoop.resetTestHooks()
        try {
            val nowMs = System.currentTimeMillis()
            val expectedSha = "abc1234def5678"

            // Unit contract checks for SecretaryLoop.isLiveNotificationProofValid (synthetic only).
            assertFalse(SecretaryLoop.isLiveNotificationProofValid(expectedSha, nowMs))

            SecretaryLoop.setLastLiveNotificationReceiptForTest(
                SecretaryLoop.LiveNotificationDraftReceipt(
                    atMs = 0L,
                    pkg = "com.example.chat",
                    buildSha = expectedSha,
                    postedOk = true,
                ),
            )
            assertFalse("Zero timestamp must fail closed", SecretaryLoop.isLiveNotificationProofValid(expectedSha, nowMs))

            SecretaryLoop.setLastLiveNotificationReceiptForTest(
                SecretaryLoop.LiveNotificationDraftReceipt(
                    atMs = nowMs,
                    pkg = "com.example.chat",
                    buildSha = expectedSha,
                    postedOk = false,
                ),
            )
            assertFalse("Failed post state must fail closed", SecretaryLoop.isLiveNotificationProofValid(expectedSha, nowMs))

            SecretaryLoop.setLastLiveNotificationReceiptForTest(
                SecretaryLoop.LiveNotificationDraftReceipt(
                    atMs = nowMs,
                    pkg = "com.example.chat",
                    buildSha = "previous_build_sha",
                    postedOk = true,
                ),
            )
            assertFalse("Mismatched build SHA must fail closed", SecretaryLoop.isLiveNotificationProofValid(expectedSha, nowMs))

            SecretaryLoop.setLastLiveNotificationReceiptForTest(
                SecretaryLoop.LiveNotificationDraftReceipt(
                    atMs = nowMs - SecretaryLoop.LIVE_NOTIFICATION_PROOF_MAX_AGE_MS - 1L,
                    pkg = "com.example.chat",
                    buildSha = expectedSha,
                    postedOk = true,
                ),
            )
            assertFalse("Stale receipt beyond freshness window must fail closed", SecretaryLoop.isLiveNotificationProofValid(expectedSha, nowMs))

            SecretaryLoop.setLastLiveNotificationReceiptForTest(
                SecretaryLoop.LiveNotificationDraftReceipt(
                    atMs = nowMs,
                    pkg = "com.example.chat",
                    buildSha = expectedSha,
                    postedOk = true,
                ),
            )
            assertFalse("NOT_AVAILABLE build SHA must fail closed", SecretaryLoop.isLiveNotificationProofValid("NOT_AVAILABLE", nowMs))
            assertTrue(
                "Synthetic unit check: matching build SHA + postedOk=true + fresh timestamp validates",
                SecretaryLoop.isLiveNotificationProofValid(expectedSha, nowMs),
            )

            // UI contract check: mismatched/synthetic receipt in Robolectric MUST remain UNTESTED.
            SecretaryLoop.mode = SecretaryDeliveryMode.REQUIRE_USER_TAP
            SecretaryLoop.setLastLiveNotificationReceiptForTest(
                SecretaryLoop.LiveNotificationDraftReceipt(
                    atMs = nowMs,
                    pkg = "com.example.chat",
                    buildSha = "synthetic_mismatch_sha",
                    postedOk = true,
                ),
            )
            composeRule.setContent {
                MaterialTheme {
                    SelfTestSuiteScreen(hasLiveModel = true)
                }
            }
            composeRule.onNodeWithText("Run: ${RunnerSelfChecks.SECRETARY_SPEC.title}")
                .performScrollTo()
                .performClick()
            composeRule.onNode(hasText("UNTESTED [", substring = true))
                .performScrollTo()
                .assertIsDisplayed()
            composeRule.onNode(hasText("liveNotificationProofVerified=false", substring = true))
                .performScrollTo()
                .assertIsDisplayed()
        } finally {
            SecretaryLoop.resetTestHooks()
        }
    }

    @Test
    fun dockTabWalk_debugVsReleaseClamping() {
        val debugTabs = visibleDockTabs(isDebug = true)
        val releaseTabs = visibleDockTabs(isDebug = false)

        assertEquals(6, debugTabs.size)
        assertEquals("Tests", debugTabs[TAB_TESTS])
        assertEquals(5, releaseTabs.size)
        assertFalse(releaseTabs.contains("Tests"))
        assertFalse(releaseTabs.contains("Horus"))

        for (idx in debugTabs.indices) {
            assertEquals(idx, clampDockTab(idx, isDebug = true))
        }
        for (idx in releaseTabs.indices) {
            assertEquals(idx, clampDockTab(idx, isDebug = false))
        }
        assertEquals(TAB_HUB, clampDockTab(TAB_TESTS, isDebug = false))
        assertEquals(TAB_STATUS, clampDockTab(TAB_STATUS, isDebug = false))
    }
}
