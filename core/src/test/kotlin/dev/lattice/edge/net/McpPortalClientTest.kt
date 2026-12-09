package dev.lattice.edge.net

import dev.lattice.edge.screen.AuditReceipt
import dev.lattice.edge.screen.AuditReceiptStatus
import dev.lattice.edge.screen.McpConnectorTarget
import dev.lattice.edge.screen.ScreenContextPayload
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McpPortalClientTest {

    private val payload = ScreenContextPayload.bounded(
        packageName = "com.example.docs",
        redactedText = "redacted screen snippet",
        nodeCount = 2,
        capturedAtEpochMs = 1_700_000_000_500L,
    )

    private fun confirmedReceipt(connector: McpConnectorTarget) = AuditReceipt(
        receiptId = "rec-ok",
        sha256_12 = payload.sha256_12,
        destination = "https://lattice.pathofphi.com/mcp",
        connector = connector,
        approved = true,
        timestampMs = 1_700_000_000_600L,
        status = AuditReceiptStatus.CONFIRMED,
    )

    @Test
    fun `rejects unapproved AuditReceipt locally with zero HTTP requests`() = runTest {
        MockWebServer().use { server ->
            server.start()
            val client = McpPortalClient()
            val denied = confirmedReceipt(McpConnectorTarget.CLOUDFLARE_PORTAL).copy(
                approved = false,
                status = AuditReceiptStatus.DENIED_UNCONFIRMED,
            )
            val result = client.dispatchScreenContext(
                endpointUrl = server.url("/mcp").toString(),
                payload = payload,
                receipt = denied,
                cfAccessClientId = "cf-id",
                cfAccessClientSecret = "cf-secret",
            )
            assertTrue(result is McpDispatchResult.NotVerified)
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun `sends Cloudflare Access headers and returns Delivered on 200 JSON`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body("""{"ok":true}""")
                    .build(),
            )
            server.start()

            val client = McpPortalClient()
            val result = client.dispatchScreenContext(
                endpointUrl = server.url("/mcp").toString(),
                payload = payload,
                receipt = confirmedReceipt(McpConnectorTarget.CLOUDFLARE_PORTAL),
                cfAccessClientId = "test-cf-id",
                cfAccessClientSecret = "test-cf-secret",
            )

            assertTrue(result is McpDispatchResult.Delivered)
            val req = server.takeRequest()
            assertEquals("test-cf-id", req.headers[CfAccess.HEADER_CF_ID])
            assertEquals("test-cf-secret", req.headers[CfAccess.HEADER_CF_SECRET])
        }
    }

    @Test
    fun `returns NotVerified on 401 Access rejection`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse.Builder()
                    .code(401)
                    .addHeader("Content-Type", "text/html")
                    .body("<html>Access denied</html>")
                    .build(),
            )
            server.start()

            val client = McpPortalClient()
            val result = client.dispatchScreenContext(
                endpointUrl = server.url("/mcp").toString(),
                payload = payload,
                receipt = confirmedReceipt(McpConnectorTarget.CLOUDFLARE_PORTAL),
                cfAccessClientId = "test-cf-id",
                cfAccessClientSecret = "test-cf-secret",
            )

            assertTrue(result is McpDispatchResult.NotVerified)
            val nv = result as McpDispatchResult.NotVerified
            assertEquals(401, nv.statusCode)
            assertEquals("not_verified", nv.verificationState)
        }
    }

    @Test
    fun `dispatches to Vercel MCP without Cloudflare Access headers`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body("""{"ok":true}""")
                    .build(),
            )
            server.start()

            val client = McpPortalClient()
            val result = client.dispatchScreenContext(
                endpointUrl = server.url("/api/mcp").toString(),
                payload = payload,
                receipt = confirmedReceipt(McpConnectorTarget.VERCEL_MCP),
            )

            assertTrue(result is McpDispatchResult.Delivered)
            val req = server.takeRequest()
            assertEquals(null, req.headers[CfAccess.HEADER_CF_ID])
        }
    }
}
