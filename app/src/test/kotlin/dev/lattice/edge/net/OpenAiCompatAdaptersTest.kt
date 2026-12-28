package dev.lattice.edge.net

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import dev.lattice.edge.screen.ConfirmationBroker as ScreenConfirmationBroker
import dev.lattice.edge.screen.McpConnectorTarget
import dev.lattice.edge.tools.ConfirmationBroker
import dev.lattice.edge.tools.ConfirmationStatus
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class OpenAiCompatAdaptersTest {
    @Test
    fun `secret resolver normalizes blank handles and blank values to null`() = runTest {
        val seen = mutableListOf<String>()
        val store = mapOf(
            "openai_key" to "  sk-opaque-123  ",
            "empty_key" to "   ",
        )
        val resolver = SecretStoreHandleResolver { handle ->
            seen += handle
            store[handle].orEmpty()
        }

        assertNull(resolver.resolve(""))
        assertNull(resolver.resolve("   "))
        assertTrue(seen.isEmpty())

        assertNull(resolver.resolve("missing_key"))
        assertNull(resolver.resolve("empty_key"))
        assertEquals("sk-opaque-123", resolver.resolve("  openai_key  "))
        assertEquals(listOf("missing_key", "empty_key", "openai_key"), seen)
    }

    @Test
    fun `confirmation prompt fails closed on NO_UI`() = runTest {
        val broker = ConfirmationBroker(rpcTimeoutMs = 200L)
        val prompt = ToolsBrokerConfirmationPrompt(broker = broker, rpcWaitMs = 200L)

        val approved = prompt.requestApproval(
            payloadSha256_12 = "abcdef012345",
            connector = McpConnectorTarget.VERCEL_MCP,
            destination = "https://api.example.com/v1/chat/completions",
        )

        assertFalse(approved)
        assertEquals(ConfirmationStatus.NO_UI, broker.auditLog.value.last().status)
    }

    @Test
    fun `confirmation prompt fails closed on DENIED and displays sha256_12 only`() = runTest {
        val broker = ConfirmationBroker(rpcTimeoutMs = 1_000L)
        broker.uiVisible(true)
        val prompt = ToolsBrokerConfirmationPrompt(
            broker = broker,
            sessionIdProvider = { "session-1" },
            rpcWaitMs = 1_000L,
        )

        val result = async {
            prompt.requestApproval(
                payloadSha256_12 = "ABCDEF012345",
                connector = McpConnectorTarget.CLOUDFLARE_PORTAL,
                destination = "https://api.example.com/v1/chat/completions",
            )
        }

        val req = broker.pending.first { it != null }!!
        assertEquals("sha256_12=abcdef012345", req.summary)
        assertEquals("sha256_12: abcdef012345", req.argumentsText)
        assertEquals("CLOUDFLARE_PORTAL -> https://api.example.com/v1/chat/completions", req.targetLabel)
        broker.answer(req.id, false)

        assertFalse(result.await())
        assertEquals(ConfirmationStatus.DENIED, broker.auditLog.value.last().status)
    }

    @Test
    fun `confirmation prompt payload contains only sha256_12 connector and destination`() = runTest {
        val toolsBroker = ConfirmationBroker(rpcTimeoutMs = 1_000L)
        toolsBroker.uiVisible(true)
        val prompt = ToolsBrokerConfirmationPrompt(
            broker = toolsBroker,
            sessionIdProvider = { "session-payload-check" },
            rpcWaitMs = 1_000L,
        )
        val rawPromptText = "ULTRA_SECRET_RAW_USER_PROMPT_TEXT_9988"
        val digest = "deadbeef1234"
        val connector = McpConnectorTarget.CLOUDFLARE_PORTAL
        val destination = "https://api.example.com/v1/chat/completions"

        val result = async {
            prompt.requestApproval(
                payloadSha256_12 = digest,
                connector = connector,
                destination = destination,
            )
        }

        val req = toolsBroker.pending.first { it != null }!!
        assertEquals(ToolsBrokerConfirmationPrompt.DEFAULT_TOOL_NAME, req.tool)
        assertEquals("Allow outbound chat?", req.heading)
        assertEquals("sha256_12=$digest", req.summary)
        assertEquals("sha256_12: $digest", req.argumentsText)
        assertEquals("${connector.name} -> $destination", req.targetLabel)
        assertFalse(req.summary.contains(rawPromptText))
        assertFalse(req.argumentsText.orEmpty().contains(rawPromptText))
        assertFalse(req.targetLabel.orEmpty().contains(rawPromptText))
        assertFalse(req.heading.orEmpty().contains(rawPromptText))
        toolsBroker.answer(req.id, true)

        assertTrue(result.await())
        val receipt = toolsBroker.auditLog.value.last()
        assertEquals(ConfirmationStatus.APPROVED, receipt.status)
        assertFalse(receipt.toString().contains(rawPromptText))
    }

    @Test
    fun `secret missing via SecretStoreHandleResolver fails closed with zero HTTP requests`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val toolsBroker = ConfirmationBroker(rpcTimeoutMs = 1_000L)
            toolsBroker.uiVisible(true)
            val resolver = SecretStoreHandleResolver { _ -> "" }
            val transport = OpenAiCompatChatTransport(
                config = OpenAiCompatEndpointConfig(
                    baseUrl = server.url("/").toString(),
                    model = "gpt-test-mini",
                    secretHandle = "missing_secret_handle",
                    requireAuth = true,
                    allowLocalLoopback = true,
                    connectTimeoutMs = 1_000L,
                    readTimeoutMs = 2_000L,
                    callTimeoutMs = 3_000L,
                    maxResponseBytes = 64L * 1024,
                ),
                secretResolver = resolver,
                confirmationPolicy = OutboundChatConfirmationPolicy(
                    broker = ScreenConfirmationBroker(
                        clockMs = { 1_700_000_000_000L },
                        idGenerator = { "receipt-missing-secret" },
                    ),
                    prompt = ToolsBrokerConfirmationPrompt(
                        broker = toolsBroker,
                        rpcWaitMs = 1_000L,
                    ),
                ),
                resolve = { listOf(InetAddress.getByName("127.0.0.1")) },
                clockMs = { 1_700_000_000_000L },
            )

            val result = transport.complete(listOf(ChatMsg(Role.USER, "hello without secret")))
            assertTrue("Expected MissingSecret failure, got $result", result is OpenAiChatResult.Failure.MissingSecret)
            assertEquals("Zero HTTP requests may be sent when secret is missing", 0, server.requestCount)
        } finally {
            server.close()
        }
    }

    @Test
    fun `confirmation prompt fails closed on PENDING_QUEUED`() = runTest {
        val broker = ConfirmationBroker(rpcTimeoutMs = 50L)
        broker.uiVisible(true)
        val prompt = ToolsBrokerConfirmationPrompt(broker = broker, rpcWaitMs = 50L)

        val approved = prompt.requestApproval(
            payloadSha256_12 = "0123456789ab",
            connector = McpConnectorTarget.VERCEL_MCP,
            destination = "https://api.example.com/v1/chat/completions",
        )

        assertFalse(approved)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, broker.auditLog.value.last().status)
    }

    @Test
    fun `confirmation prompt allows when APPROVED and rejects invalid digest`() = runTest {
        val broker = ConfirmationBroker(rpcTimeoutMs = 1_000L)
        broker.uiVisible(true)
        val prompt = ToolsBrokerConfirmationPrompt(broker = broker, rpcWaitMs = 1_000L)

        assertFalse(
            prompt.requestApproval(
                payloadSha256_12 = "not-a-digest",
                connector = McpConnectorTarget.VERCEL_MCP,
                destination = "https://api.example.com/v1/chat/completions",
            ),
        )
        assertTrue(broker.auditLog.value.isEmpty())

        val result = async {
            prompt.requestApproval(
                payloadSha256_12 = "0123456789ab",
                connector = McpConnectorTarget.VERCEL_MCP,
                destination = "https://api.example.com/v1/chat/completions",
            )
        }
        val req = broker.pending.first { it != null }!!
        broker.answer(req.id, true)

        assertTrue(result.await())
        assertEquals(ConfirmationStatus.APPROVED, broker.auditLog.value.last().status)
    }
}
