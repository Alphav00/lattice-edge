package dev.lattice.edge.ui

import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Compose UI checks for the Phi board handoff inspector and its saveable state. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1000dp-h3000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhiBoardUiTest {
    @get:Rule val rule = createComposeRule()

    @Test fun handoff_inspector_starts_collapsed_and_toggles() {
        rule.setContent { PhiBoard() }
        rule.onNodeWithText("▸ Handoff payload").assertExists()
        rule.onNodeWithText("SYSTEM:", substring = true).assertDoesNotExist()

        rule.onNodeWithText("▸ Handoff payload").performClick()
        rule.onNodeWithText("▾ Handoff payload").assertExists()
        rule.onNodeWithText("SYSTEM:", substring = true).assertExists()

        rule.onNodeWithText("▾ Handoff payload").performClick()
        rule.onNodeWithText("▸ Handoff payload").assertExists()
        rule.onNodeWithText("SYSTEM:", substring = true).assertDoesNotExist()
    }

    @Test fun selected_tile_and_open_inspector_survive_state_restore() {
        val restoration = StateRestorationTester(rule)
        restoration.setContent { PhiBoard() }
        rule.onNodeWithText("Tile C2 · Runner lane").assertExists()
        rule.onNodeWithContentDescription("Tile A2", substring = true).performClick()
        rule.onNodeWithText("Tile A2 · Runner lane").assertExists()
        rule.onNodeWithText("▸ Handoff payload").performClick()
        rule.onNodeWithText("▾ Handoff payload").assertExists()

        restoration.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("Tile A2 · Runner lane").assertExists()
        rule.onNodeWithText("▾ Handoff payload").assertExists()
    }

    @Test fun handoff_inspector_is_reachable_without_a_controller_and_says_it_is_unavailable() {
        rule.setContent { PhiBoard(controller = null) }
        rule.onNodeWithText("▸ Handoff payload").assertExists()
        rule.onNodeWithText("▸ Handoff payload").performClick()
        rule.onNodeWithText("▾ Handoff payload").assertExists()
        rule.onNodeWithText("SYSTEM:", substring = true).assertExists()
        rule.onNodeWithText("Draft controller unavailable", substring = true).assertExists()
    }
}
