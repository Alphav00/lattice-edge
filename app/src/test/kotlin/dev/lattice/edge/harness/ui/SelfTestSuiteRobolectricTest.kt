package dev.lattice.edge.harness.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.lattice.edge.harness.RunnerSelfChecks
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
