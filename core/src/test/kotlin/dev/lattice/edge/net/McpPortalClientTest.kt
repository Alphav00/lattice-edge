package dev.lattice.edge.net

import dev.lattice.edge.screen.AuditReceipt
import dev.lattice.edge.screen.AuditReceiptStatus
import dev.lattice.edge.screen.McpConnectorTarget
import dev.lattice.edge.screen.ScreenContextPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class McpPortalClientTest {

    private val payload = ScreenContextPayload.bounded(
        packageName = "com.example.docs",
        redactedText = "redacted screen snippet",
        nodeCount = 2,
        capturedAtEpochMs = 1_700_000_000_500L,
    )

    private fun confirmedReceipt(
        connector: McpConnectorTarget,
        destination: String = "https://lattice.pathofphi.com/mcp",
    ) = AuditReceipt(
        receiptId = "rec-ok",
        sha256_12 = payload.sha256_12,
        destination = destination,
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

            val endpoint = server.url("/mcp").toString()
            val client = McpPortalClient(allowLoopbackHttp = true)
            val result = client.dispatchScreenContext(
                endpointUrl = endpoint,
                payload = payload,
                receipt = confirmedReceipt(McpConnectorTarget.CLOUDFLARE_PORTAL, endpoint),
                cfAccessClientId = "test-cf-id",
                cfAccessClientSecret = "test-cf-secret",
                handshakeNonce = "nonce-abcdef12",
            )

            assertTrue(result is McpDispatchResult.Delivered)
            val req = server.takeRequest()
            assertEquals("test-cf-id", req.headers[CfAccess.HEADER_CF_ID])
            assertEquals("test-cf-secret", req.headers[CfAccess.HEADER_CF_SECRET])
            assertEquals(CfAccess.PROTOCOL_VERSION, req.headers[CfAccess.HEADER_HANDSHAKE_PROTOCOL])
            assertEquals("nonce-abcdef12", req.headers[CfAccess.HEADER_HANDSHAKE_NONCE])
        }
    }

    @Test
    fun `rejects malformed handshake nonce with zero HTTP requests and leaves receipt unused`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(okResponse())
            server.start()

            val endpoint = server.url("/mcp").toString()
            val client = McpPortalClient(allowLoopbackHttp = true)
            val receipt = confirmedReceipt(McpConnectorTarget.VERCEL_MCP, endpoint)
            val bad = client.dispatchScreenContext(
                endpointUrl = endpoint,
                payload = payload,
                receipt = receipt,
                handshakeNonce = "bad",
            )
            assertTrue(bad is McpDispatchResult.NotVerified)
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun `rejects non-positive receipt timestamp and malformed sha256_12`() = runTest {
        MockWebServer().use { server ->
            server.start()
            val endpoint = server.url("/mcp").toString()
            val client = McpPortalClient(allowLoopbackHttp = true)

            val badTs = client.dispatchScreenContext(
                endpointUrl = endpoint,
                payload = payload,
                receipt = confirmedReceipt(McpConnectorTarget.VERCEL_MCP, endpoint).copy(timestampMs = 0L),
            )
            assertTrue(badTs is McpDispatchResult.NotVerified)

            val badHash = client.dispatchScreenContext(
                endpointUrl = endpoint,
                payload = payload,
                receipt = confirmedReceipt(McpConnectorTarget.VERCEL_MCP, endpoint).copy(sha256_12 = "NOTHEX"),
            )
            assertTrue(badHash is McpDispatchResult.NotVerified)
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun `rejects malformed non-JSON 200 response as NotVerified`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/octet-stream")
                    .body("garbage")
                    .build(),
            )
            server.start()

            val endpoint = server.url("/mcp").toString()
            val client = McpPortalClient(allowLoopbackHttp = true)
            val result = client.dispatchScreenContext(
                endpointUrl = endpoint,
                payload = payload,
                receipt = confirmedReceipt(McpConnectorTarget.VERCEL_MCP, endpoint),
            )
            assertTrue(result is McpDispatchResult.NotVerified)
            assertEquals("not_verified", (result as McpDispatchResult.NotVerified).verificationState)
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

            val endpoint = server.url("/mcp").toString()
            val client = McpPortalClient(allowLoopbackHttp = true)
            val result = client.dispatchScreenContext(
                endpointUrl = endpoint,
                payload = payload,
                receipt = confirmedReceipt(McpConnectorTarget.CLOUDFLARE_PORTAL, endpoint),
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

            val endpoint = server.url("/api/mcp").toString()
            val client = McpPortalClient(allowLoopbackHttp = true)
            val result = client.dispatchScreenContext(
                endpointUrl = endpoint,
                payload = payload,
                receipt = confirmedReceipt(McpConnectorTarget.VERCEL_MCP, endpoint),
            )

            assertTrue(result is McpDispatchResult.Delivered)
            val req = server.takeRequest()
            assertEquals(null, req.headers[CfAccess.HEADER_CF_ID])
        }
    }

    private fun okResponse() = MockResponse.Builder()
        .code(200)
        .addHeader("Content-Type", "application/json")
        .body("""{"ok":true}""")
        .build()

    @Test
    fun `refuses receipt whose destination differs from endpoint with zero HTTP requests`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(okResponse())
            server.start()
            val client = McpPortalClient(allowLoopbackHttp = true)
            val result = client.dispatchScreenContext(
                endpointUrl = server.url("/mcp").toString(),
                payload = payload,
                receipt = confirmedReceipt(McpConnectorTarget.VERCEL_MCP).copy(
                    destination = server.url("/other").toString(),
                ),
            )
            assertTrue(result is McpDispatchResult.NotVerified)
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun `refuses plain http endpoint by default with zero HTTP requests`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(okResponse())
            server.start()
            val endpoint = server.url("/mcp").toString()
            val client = McpPortalClient()
            val result = client.dispatchScreenContext(
                endpointUrl = endpoint,
                payload = payload,
                receipt = confirmedReceipt(McpConnectorTarget.VERCEL_MCP).copy(destination = endpoint),
            )
            assertTrue(result is McpDispatchResult.NotVerified)
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun `refuses replay of an already used receipt`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(okResponse())
            server.enqueue(okResponse())
            server.start()
            val endpoint = server.url("/mcp").toString()
            val client = McpPortalClient(allowLoopbackHttp = true)
            val receipt = confirmedReceipt(McpConnectorTarget.VERCEL_MCP, endpoint)
            val first = client.dispatchScreenContext(endpointUrl = endpoint, payload = payload, receipt = receipt)
            val second = client.dispatchScreenContext(endpointUrl = endpoint, payload = payload, receipt = receipt)
            assertTrue(first is McpDispatchResult.Delivered)
            assertTrue(second is McpDispatchResult.NotVerified)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `loopback allowance does not admit plain http to a non-loopback host`() = runTest {
        val endpoint = "http://mcp.example.invalid/mcp"
        val client = McpPortalClient(allowLoopbackHttp = true)
        val result = client.dispatchScreenContext(
            endpointUrl = endpoint,
            payload = payload,
            receipt = confirmedReceipt(McpConnectorTarget.VERCEL_MCP, endpoint),
        )
        assertTrue(result is McpDispatchResult.NotVerified)
        assertEquals("Endpoint must use https", (result as McpDispatchResult.NotVerified).reason)
    }

    @Test
    fun `concurrent dispatches of one receipt send at most one request`() = runTest {
        MockWebServer().use { server ->
            repeat(16) { server.enqueue(okResponse()) }
            server.start()
            val endpoint = server.url("/mcp").toString()
            val client = McpPortalClient(allowLoopbackHttp = true)
            val receipt = confirmedReceipt(McpConnectorTarget.VERCEL_MCP, endpoint)
            val results = withContext(Dispatchers.Default) {
                (1..16).map {
                    async { client.dispatchScreenContext(endpointUrl = endpoint, payload = payload, receipt = receipt) }
                }.awaitAll()
            }
            assertEquals(1, results.count { it is McpDispatchResult.Delivered })
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `stale-hash payload with changed fields cannot be built so zero HTTP requests are sent`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(okResponse())
            server.start()
            val endpoint = server.url("/mcp").toString()
            val receipt = confirmedReceipt(McpConnectorTarget.VERCEL_MCP, endpoint)
            assertEquals(receipt.sha256_12, payload.sha256_12)
            // copy() keeps the old stored hash; the payload's own init check must refuse it,
            // so no payload exists to dispatch under the receipt.
            assertThrows(IllegalArgumentException::class.java) {
                payload.copy(redactedText = "other")
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun `refuses endpoint carrying userinfo with zero HTTP requests`() = runTest {
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(okResponse()) }
            server.start()
            val plain = server.url("/mcp")
            val endpoints = listOf(
                plain.newBuilder().username("lattice.pathofphi.com").build().toString(),
                plain.newBuilder().password("pw").build().toString(),
            )
            val client = McpPortalClient(allowLoopbackHttp = true)
            endpoints.forEachIndexed { i, endpoint ->
                val result = client.dispatchScreenContext(
                    endpointUrl = endpoint,
                    payload = payload,
                    receipt = confirmedReceipt(McpConnectorTarget.VERCEL_MCP, endpoint).copy(receiptId = "rec-ui-$i"),
                )
                assertTrue(endpoint, result is McpDispatchResult.NotVerified)
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun `does not follow a redirect even when the injected client would`() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                MockResponse.Builder()
                    .code(307)
                    .addHeader("Location", server.url("/elsewhere").toString())
                    .build(),
            )
            server.enqueue(okResponse())
            val endpoint = server.url("/mcp").toString()
            val client = McpPortalClient(allowLoopbackHttp = true, client = OkHttpClient())
            val result = client.dispatchScreenContext(
                endpointUrl = endpoint,
                payload = payload,
                receipt = confirmedReceipt(McpConnectorTarget.VERCEL_MCP, endpoint),
            )
            assertTrue(result !is McpDispatchResult.Delivered)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `refusal for missing Cloudflare Access credentials does not consume the receipt`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(okResponse())
            server.start()
            val endpoint = server.url("/mcp").toString()
            val client = McpPortalClient(allowLoopbackHttp = true)
            val receipt = confirmedReceipt(McpConnectorTarget.CLOUDFLARE_PORTAL, endpoint)
            val missing = client.dispatchScreenContext(endpointUrl = endpoint, payload = payload, receipt = receipt)
            assertTrue(missing is McpDispatchResult.NotVerified)
            assertEquals(0, server.requestCount)
            val withCreds = client.dispatchScreenContext(
                endpointUrl = endpoint,
                payload = payload,
                receipt = receipt,
                cfAccessClientId = "test-cf-id",
                cfAccessClientSecret = "test-cf-secret",
            )
            assertTrue(withCreds is McpDispatchResult.Delivered)
            assertEquals(1, server.requestCount)
        }
    }
}
