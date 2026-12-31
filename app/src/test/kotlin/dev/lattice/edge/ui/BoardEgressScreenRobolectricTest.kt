package dev.lattice.edge.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.lattice.edge.egress.BoardEgressController
import dev.lattice.edge.egress.LocalLoopbackTransport
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1000dp-h3000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BoardEgressScreenRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun loopbackControls_transitionStateSeqAndPinnedKeyframes() {
        val transport = LocalLoopbackTransport()
        val controller = BoardEgressController(transport)
        composeRule.setContent {
            MaterialTheme {
                BoardEgressScreen(controller = controller)
            }
        }

        composeRule.onNodeWithText("Binding: DISCONNECTED · DISCONNECTED | seq=0 | frames=0 | keyframes=0 | history=1")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Disconnect").assertIsNotEnabled()

        composeRule.onNodeWithText("Connect").performClick()
        composeRule.onNodeWithText("Binding: LOOPBACK · CONNECTED | seq=1 | frames=1 | keyframes=1 | history=3")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Disconnect").assertIsEnabled()

        composeRule.onNodeWithText("Reconnect").performClick()
        composeRule.onNodeWithText("Binding: LOOPBACK · CONNECTED | seq=2 | frames=2 | keyframes=2 | history=6")
            .assertIsDisplayed()

        composeRule.onNodeWithText("Disconnect").performClick()
        composeRule.onNodeWithText("Binding: DISCONNECTED · DISCONNECTED | seq=2 | frames=2 | keyframes=2 | history=7")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Disconnect").assertIsNotEnabled()
    }
}
