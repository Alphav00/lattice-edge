package dev.lattice.edge.harness.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lattice.edge.harness.RunnerSelfChecks
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented Compose UI-driving tests for [SelfTestSuiteScreen].
 * Verifies honest labeling, pre-run failure conditions, individual Run/Copy actions,
 * and fail-closed statuses without ADB scaffolding or synthetic PASS claims.
 */
@RunWith(AndroidJUnit4::class)
class SelfTestScreenTest {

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

        // Ensure stale overclaiming title is not shown.
        assertTrue(
            composeRule.onAllNodesWithText("Regression Test Suite", substring = true)
                .fetchSemanticsNodes()
                .isEmpty(),
        )

        // All four component specs show their written failure condition before running.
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
        assertTrue(
            "Expected SYNTHETIC_FALLBACK status badge after running embedder check",
            composeRule.onAllNodes(hasText("SYNTHETIC_FALLBACK [", substring = true))
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )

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
            "Expected REAL GATE CHECK badge after running placeholder check",
            composeRule.onAllNodes(hasText("REAL GATE CHECK", substring = true))
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )

        // 4. Thermal gate check runs and renders receipt metadata line for all 4 checks.
        composeRule.onNodeWithText("Run: ${RunnerSelfChecks.THERMAL_SPEC.title}")
            .performScrollTo()
            .performClick()
        val shaLines = composeRule.onAllNodes(hasText("sha=", substring = true))
            .fetchSemanticsNodes()
            .size
        assertTrue("Expected receipt sha= lines for all 4 checks, got $shaLines", shaLines >= 4)

        val copyReceiptCount = composeRule.onAllNodesWithText("Copy Receipt")
            .fetchSemanticsNodes()
            .size
        assertTrue("Expected Copy Receipt buttons after running checks", copyReceiptCount >= 4)

        // Coverage registry button is reachable and clickable.
        composeRule.onNodeWithText("Copy Coverage Registry")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
    }
}
