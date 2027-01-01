package dev.lattice.edge.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import dev.lattice.edge.egress.BoardEgressController
import dev.lattice.edge.egress.HttpBoardEgressTransport
import dev.lattice.edge.egress.LocalLoopbackTransport
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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

    @Test
    fun transportToggle_defaultsLoopbackAndSwitchesToLiveHttps() {
        val loopback = BoardEgressController(LocalLoopbackTransport())
        composeRule.setContent {
            var useLiveHttps by remember { mutableStateOf(false) }
            var endpoint by remember { mutableStateOf("") }
            val live = remember(endpoint) {
                BoardEgressController(
                    HttpBoardEgressTransport(HttpBoardEgressTransport.EndpointConfig(baseUrl = endpoint)),
                )
            }
            MaterialTheme {
                BoardEgressScreen(
                    controller = if (useLiveHttps) live else loopback,
                    useLiveHttps = useLiveHttps,
                    liveEndpointUrl = endpoint,
                    onToggleLiveHttps = { useLiveHttps = it },
                    onLiveEndpointUrlChange = { endpoint = it },
                )
            }
        }

        composeRule.onNodeWithText("Local Loopback").assertIsDisplayed()
        composeRule.onNodeWithText("Live HTTPS").assertIsDisplayed()
        composeRule.onNodeWithText("Connect").assertIsDisplayed()

        composeRule.onNodeWithText("Live HTTPS").performClick()
        composeRule.onNodeWithContentDescription("Live HTTPS agency endpoint URL").assertIsDisplayed()
        composeRule.onNodeWithText("Binding: DISCONNECTED · DISCONNECTED | seq=0 | frames=0 | keyframes=0 | history=0")
            .assertIsDisplayed()
    }

    @Test
    fun liveHttpsMissingReceiptId_surfacesFailClosedBannerAndStaysDisconnected() {
        val client = OkHttpClient.Builder()
            .followRedirects(false)
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "application/json")
                    .body("{\"ok\":true}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val controller = BoardEgressController(
            HttpBoardEgressTransport(
                config = HttpBoardEgressTransport.EndpointConfig(baseUrl = "https://agency.example.test"),
                clientOverride = client,
            ),
        )
        composeRule.setContent {
            MaterialTheme {
                BoardEgressScreen(controller = controller)
            }
        }

        composeRule.onNodeWithContentDescription("Outbound message payload input")
            .performTextInput("hello telemetry")
        composeRule.onNodeWithText("Validate & Send").performClick()

        composeRule.onNodeWithText("FAIL_CLOSED: transport rejected or failed").assertIsDisplayed()
        composeRule.onNodeWithText("MISSING_RECEIPT_ID: HTTP 200 lacked X-Receipt-Id header").assertIsDisplayed()
        composeRule.onNodeWithText("Binding: DISCONNECTED · DISCONNECTED | seq=1 | frames=1 | keyframes=0 | history=0")
            .assertIsDisplayed()
    }

    @Test
    fun liveHttpsAccessRejection_surfacesFailClosedBannerAndStaysDisconnected() {
        val client = OkHttpClient.Builder()
            .followRedirects(false)
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "text/html; charset=utf-8")
                    .body("<html>cloudflareaccess login</html>".toResponseBody("text/html".toMediaType()))
                    .build()
            }
            .build()
        val controller = BoardEgressController(
            HttpBoardEgressTransport(
                config = HttpBoardEgressTransport.EndpointConfig(baseUrl = "https://agency.example.test"),
                clientOverride = client,
            ),
        )
        composeRule.setContent {
            MaterialTheme {
                BoardEgressScreen(controller = controller)
            }
        }

        composeRule.onNodeWithContentDescription("Outbound message payload input")
            .performTextInput("hello telemetry")
        composeRule.onNodeWithText("Validate & Send").performClick()

        composeRule.onNodeWithText("FAIL_CLOSED: transport rejected or failed").assertIsDisplayed()
        composeRule.onNodeWithText("ACCESS_REJECTED_200: Cloudflare Access rejected egress request").assertIsDisplayed()
        composeRule.onNodeWithText("Binding: DISCONNECTED · DISCONNECTED | seq=1 | frames=1 | keyframes=0 | history=0")
            .assertIsDisplayed()
    }
}
