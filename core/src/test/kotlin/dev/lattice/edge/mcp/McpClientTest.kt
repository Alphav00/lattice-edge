package dev.lattice.edge.mcp

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class McpClientTest {
    private fun loopbackClient(timeoutMs: Long = 2000, allowLoopback: Boolean = true): McpClient {
        val http = OkHttpClient.Builder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs + 500, TimeUnit.MILLISECONDS)
            .build()
        return McpClient(allowLoopback, http)
    }

    private fun jsonResponse(body: String, session: String? = null): MockResponse =
        MockResponse.Builder()
            .code(200)
            .addHeader("Content-Type", "application/json")
            .apply { if (session != null) addHeader(McpClient.SESSION_HEADER, session) }
            .body(body)
            .build()

    private fun accepted(): MockResponse = MockResponse.Builder().code(202).build()

    private fun rpc(id: Int, resultJson: String): String = """{"jsonrpc":"2.0","id":$id,"result":$resultJson}"""

    private fun config(server: MockWebServer, path: String = "/mcp", auth: McpAuth = McpAuth.None): McpServerConfig =
        McpServerConfig("s1", "Lattice portal", server.url(path).toString(), auth)

    private fun bodyOf(request: RecordedRequest): String = request.body!!.utf8()

    @Test fun connect_initializes_keeps_session_and_lists_tools() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                jsonResponse(
                    rpc(1, """{"protocolVersion":"${McpClient.PROTOCOL_VERSION}","capabilities":{},"serverInfo":{"name":"portal","version":"1"}}"""),
                    session = "sess-1",
                ),
            )
            server.enqueue(accepted())
            server.enqueue(
                jsonResponse(
                    rpc(
                        2,
                        """{"tools":[{"name":"search","description":"Search pages.","inputSchema":{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]},"annotations":{"readOnlyHint":true}}]}""",
                    ),
                ),
            )
            val result = loopbackClient().connect(config(server)) { error("no secret needed") }
            val connected = result as? McpConnectResult.Connected ?: error("expected connected, got $result")
            assertEquals("sess-1", connected.sessionId)
            assertEquals(1, connected.tools.size)
            val tool = connected.tools.single()
            assertEquals("search", tool.name)
            assertEquals("Search pages.", tool.description)
            assertEquals("""{"query":"<string>"}""", tool.example)
            assertTrue(tool.isRead)

            val init = server.takeRequest()
            assertEquals("POST", init.method)
            assertEquals("/mcp", init.target)
            assertEquals(null, init.headers[McpClient.SESSION_HEADER])
            val initBody = bodyOf(init)
            assertTrue(initBody.contains("\"method\":\"initialize\""))
            assertTrue(initBody.contains("\"protocolVersion\":\"${McpClient.PROTOCOL_VERSION}\""))
            assertTrue(init.headers["Accept"].orEmpty().contains("application/json"))
            assertTrue(init.headers["Accept"].orEmpty().contains("text/event-stream"))

            val note = server.takeRequest()
            assertEquals("sess-1", note.headers[McpClient.SESSION_HEADER])
            assertTrue(bodyOf(note).contains("\"method\":\"notifications/initialized\""))
            assertFalse(bodyOf(note).contains("\"id\":"))

            val list = server.takeRequest()
            assertEquals("sess-1", list.headers[McpClient.SESSION_HEADER])
            assertTrue(bodyOf(list).contains("\"method\":\"tools/list\""))
        }
    }

    @Test fun tools_list_follows_cursors() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(jsonResponse(rpc(1, """{"protocolVersion":"2025-06-18"}"""), session = "s1"))
            server.enqueue(accepted())
            server.enqueue(jsonResponse(rpc(2, """{"tools":[{"name":"a","description":"A","annotations":{"readOnlyHint":true}}],"nextCursor":"page-2"}""")))
            server.enqueue(jsonResponse(rpc(3, """{"tools":[{"name":"b","description":"B"}]}""")))
            val result = loopbackClient().connect(config(server)) { "" }
            val connected = result as? McpConnectResult.Connected ?: error("expected connected, got $result")
            assertEquals(listOf("a", "b"), connected.tools.map { it.name })
            assertTrue(connected.tools[0].isRead)
            assertFalse(connected.tools[1].isRead)

            server.takeRequest()
            server.takeRequest()
            server.takeRequest()
            val secondPage = server.takeRequest()
            assertTrue(bodyOf(secondPage).contains("\"cursor\":\"page-2\""))
        }
    }

    @Test fun tools_without_read_only_hint_are_write_tools() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(jsonResponse(rpc(1, """{"protocolVersion":"2025-06-18"}""")))
            server.enqueue(accepted())
            server.enqueue(
                jsonResponse(
                    rpc(
                        2,
                        """{"tools":[{"name":"quiet","description":"No hints"},{"name":"loud","description":"Explicit write","annotations":{"readOnlyHint":false}},{"name":"reader","description":"Explicit read","annotations":{"readOnlyHint":true}}]}""",
                    ),
                ),
            )
            val result = loopbackClient().connect(config(server)) { "" }
            val connected = result as? McpConnectResult.Connected ?: error("expected connected, got $result")
            assertEquals(listOf("quiet", "loud", "reader"), connected.tools.map { it.name })
            assertEquals(listOf(false, false, true), connected.tools.map { it.isRead })
        }
    }

    @Test fun initialize_retries_once_with_the_version_named_in_the_error() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                jsonResponse("""{"jsonrpc":"2.0","id":1,"error":{"code":-32602,"message":"Unsupported protocol version 2025-03-26"}}"""),
            )
            server.enqueue(jsonResponse(rpc(2, """{"protocolVersion":"2025-03-26"}"""), session = "sess"))
            server.enqueue(accepted())
            server.enqueue(jsonResponse(rpc(3, """{"tools":[]}""")))
            val result = loopbackClient().connect(config(server)) { "" }
            val connected = result as? McpConnectResult.Connected ?: error("expected connected, got $result")
            assertEquals("sess", connected.sessionId)
            assertTrue(connected.tools.isEmpty())
            val first = server.takeRequest()
            assertTrue(bodyOf(first).contains("\"protocolVersion\":\"${McpClient.PROTOCOL_VERSION}\""))
            val retry = server.takeRequest()
            assertTrue(bodyOf(retry).contains("\"protocolVersion\":\"2025-03-26\""))
        }
    }

    @Test fun initialize_without_a_named_version_is_unsupported() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(jsonResponse("""{"jsonrpc":"2.0","id":1,"error":{"code":-32601,"message":"Method not found"}}"""))
            val result = loopbackClient().connect(config(server)) { "" }
            val failed = result as? McpConnectResult.Failed ?: error("expected failure, got $result")
            assertEquals(McpStatus.UNSUPPORTED, failed.status)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun auth_rejection_is_reported() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(401).body("no").build())
            val failed = loopbackClient().connect(config(server)) { "" } as? McpConnectResult.Failed ?: error("expected failure")
            assertEquals(McpStatus.AUTH_REJECTED, failed.status)
            server.enqueue(MockResponse.Builder().code(403).body("no").build())
            val second = loopbackClient().connect(config(server)) { "" } as? McpConnectResult.Failed ?: error("expected failure")
            assertEquals(McpStatus.AUTH_REJECTED, second.status)
        }
    }

    @Test fun cloudflare_access_html_and_redirects_are_auth_rejected() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "text/html").body("<html>login</html>").build())
            val html = loopbackClient().connect(config(server)) { "" } as? McpConnectResult.Failed ?: error("expected failure")
            assertEquals(McpStatus.AUTH_REJECTED, html.status)

            server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "https://login.example.com").build())
            val redirect = loopbackClient().connect(config(server)) { "" } as? McpConnectResult.Failed ?: error("expected failure")
            assertEquals(McpStatus.AUTH_REJECTED, redirect.status)
        }
    }

    @Test fun redirect_mid_flow_is_auth_rejected_and_not_followed() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(jsonResponse(rpc(1, """{"protocolVersion":"2025-06-18"}""")))
            server.enqueue(accepted())
            server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "https://login.example.com").body("").build())
            val failed = loopbackClient().connect(config(server)) { "" } as? McpConnectResult.Failed ?: error("expected failure")
            assertEquals(McpStatus.AUTH_REJECTED, failed.status)
            assertEquals("Sign-in rejected (HTTP 302)", failed.message)
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun non_json_and_empty_responses_are_unsupported() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "text/plain").body("hello there").build())
            val plain = loopbackClient().connect(config(server)) { "" } as? McpConnectResult.Failed ?: error("expected failure")
            assertEquals(McpStatus.UNSUPPORTED, plain.status)

            server.enqueue(MockResponse.Builder().code(200).body("").build())
            val empty = loopbackClient().connect(config(server)) { "" } as? McpConnectResult.Failed ?: error("expected failure")
            assertEquals(McpStatus.UNSUPPORTED, empty.status)
        }
    }

    @Test fun oversized_reply_is_refused_not_read_whole() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val huge = "x".repeat((McpClient.MAX_BODY_BYTES + 10).toInt())
            server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(huge).build())
            val failed = loopbackClient().connect(config(server)) { "" } as? McpConnectResult.Failed ?: error("expected failure")
            assertEquals(McpStatus.UNSUPPORTED, failed.status)
        }
    }

    @Test fun timeout_is_unreachable() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .headersDelay(2, TimeUnit.SECONDS)
                    .body(rpc(1, """{"protocolVersion":"2025-06-18"}"""))
                    .build(),
            )
            val failed = loopbackClient(timeoutMs = 200).connect(config(server)) { "" } as? McpConnectResult.Failed ?: error("expected failure")
            assertEquals(McpStatus.UNREACHABLE, failed.status)
        }
    }

    @Test fun bearer_and_cloudflare_headers_are_sent_and_missing_secrets_rejected() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(jsonResponse(rpc(1, """{"protocolVersion":"2025-06-18"}""")))
            server.enqueue(accepted())
            server.enqueue(jsonResponse(rpc(2, """{"tools":[]}""")))
            val bearer = loopbackClient().connect(config(server, auth = McpAuth.Bearer("tok"))) { key -> "secret-$key" }
            assertTrue(bearer is McpConnectResult.Connected)
            assertEquals("Bearer secret-tok", server.takeRequest().headers["Authorization"])
            server.takeRequest(); server.takeRequest()

            server.enqueue(jsonResponse(rpc(1, """{"protocolVersion":"2025-06-18"}""")))
            server.enqueue(accepted())
            server.enqueue(jsonResponse(rpc(2, """{"tools":[]}""")))
            val cf = McpAuth.CfAccess("idKey", "secretKey")
            val cfResult = loopbackClient().connect(config(server, auth = cf)) { key -> "value-$key" }
            assertTrue(cfResult is McpConnectResult.Connected)
            val first = server.takeRequest()
            assertEquals("value-idKey", first.headers["CF-Access-Client-Id"])
            assertEquals("value-secretKey", first.headers["CF-Access-Client-Secret"])
            server.takeRequest(); server.takeRequest()

            server.enqueue(MockResponse.Builder().code(200).body("should not be used").build())
            val missing = loopbackClient().connect(config(server, auth = McpAuth.Bearer("empty"))) { "" }
            val failed = missing as? McpConnectResult.Failed ?: error("expected failure")
            assertEquals(McpStatus.AUTH_REJECTED, failed.status)
        }
    }

    @Test fun url_rules_reject_http_outside_tests_and_userinfo() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val httpUrl = server.url("/mcp").toString()
            val strict = loopbackClient(allowLoopback = false)
            val http = strict.connect(McpServerConfig("s", "Plain", httpUrl)) { "" } as? McpConnectResult.Failed ?: error("expected failure")
            assertEquals(McpStatus.UNREACHABLE, http.status)
            val userinfo = loopbackClient().connect(McpServerConfig("s", "User", "https://user:pw@example.com/mcp")) { "" } as? McpConnectResult.Failed ?: error("expected failure")
            assertEquals(McpStatus.UNREACHABLE, userinfo.status)
            val notHttp = loopbackClient().connect(McpServerConfig("s", "Bad", "ftp://example.com/mcp")) { "" } as? McpConnectResult.Failed ?: error("expected failure")
            assertEquals(McpStatus.UNREACHABLE, notHttp.status)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun call_tool_sends_arguments_and_joins_text_content() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                jsonResponse(
                    rpc(
                        1,
                        """{"content":[{"type":"text","text":"first line"},{"type":"image","data":"ignored"},{"type":"text","text":"second line"}]}""",
                    ),
                ),
            )
            val result = loopbackClient().callTool(config(server), "sess-1", "search", """{"query":"oat milk"}""") { "" }
            assertEquals(McpToolCallResult.Success("first line\nsecond line"), result)
            val request = server.takeRequest()
            assertEquals("sess-1", request.headers[McpClient.SESSION_HEADER])
            val body = bodyOf(request)
            assertTrue(body.contains("\"method\":\"tools/call\""))
            assertTrue(body.contains("\"name\":\"search\""))
            assertTrue(body.contains("\"query\":\"oat milk\""))
        }
    }

    @Test fun call_tool_reads_sse_data() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val event = """{"jsonrpc":"2.0","id":1,"result":{"content":[{"type":"text","text":"from sse"}]}}"""
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .body("event: message\ndata: $event\n\n")
                    .build(),
            )
            val result = loopbackClient().callTool(config(server), null, "search", "{}") { "" }
            assertEquals(McpToolCallResult.Success("from sse"), result)
        }
    }

    @Test fun call_tool_truncates_long_results() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val long = "x".repeat(20_000)
            server.enqueue(jsonResponse(rpc(1, """{"content":[{"type":"text","text":"$long"}]}""")))
            val result = loopbackClient().callTool(config(server), null, "search", "{}") { "" }
            val success = result as? McpToolCallResult.Success ?: error("expected success, got $result")
            assertTrue(success.text.endsWith(McpClient.TRUNCATED_SUFFIX))
            assertEquals(McpClient.MAX_RESULT_CHARS + McpClient.TRUNCATED_SUFFIX.length, success.text.length)
        }
    }

    @Test fun call_tool_errors_and_auth_rejection_are_reported() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(jsonResponse("""{"jsonrpc":"2.0","id":1,"error":{"code":-32603,"message":"Tool failed"}}"""))
            val error = loopbackClient().callTool(config(server), null, "search", "{}") { "" } as? McpToolCallResult.Failure ?: error("expected failure")
            assertEquals(McpStatus.UNREACHABLE, error.status)
            assertEquals("Tool failed", error.message)

            server.enqueue(MockResponse.Builder().code(401).body("").build())
            val auth = loopbackClient().callTool(config(server), null, "search", "{}") { "" } as? McpToolCallResult.Failure ?: error("expected failure")
            assertEquals(McpStatus.AUTH_REJECTED, auth.status)

            val badArgs = loopbackClient().callTool(config(server), null, "search", "not json") { "" } as? McpToolCallResult.Failure ?: error("expected failure")
            assertEquals(McpStatus.UNREACHABLE, badArgs.status)
            assertNotNull(badArgs.message)
            assertEquals(2, server.requestCount)
        }
    }
}
