package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import dev.lattice.edge.tools.LocalTools
import dev.lattice.edge.tools.ToolRunner
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OwuiEngineTest {
    private lateinit var server: MockWebServer

    // Test-only dummy values; not real credentials.
    private val cfId = "test-client-id.access"
    private val cfSecret = "test-client-secret"
    private val apiKey = "test-owui-key"

    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.close() }

    private fun config() = OwuiConfig(
        // MockWebServer is plain http; OwuiConfig.complete demands https, so the test swaps the scheme back.
        baseUrl = server.url("/").toString().trimEnd('/').replace("http://", "https://"),
        cfClientId = cfId, cfClientSecret = cfSecret, apiKey = apiKey, model = "llama3",
    )

    private fun engine(runner: ToolRunner? = null) = OwuiEngine(
        configProvider = { config() },
        toolRunner = runner,
        client = OwuiEngine.defaultClient().newBuilder()
            .addInterceptor { chain ->
                val req = chain.request()
                chain.proceed(req.newBuilder().url(req.url.newBuilder().scheme("http").build()).build())
            }.build(),
    )

    private fun sse(vararg data: String) = MockResponse.Builder()
        .code(200)
        .addHeader("Content-Type", "text/event-stream")
        .body(data.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n")
        .build()

    @Test fun chat_request_carries_access_and_bearer_headers_and_streams() = runTest {
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"content":"Hel"}}]}""",
                """{"choices":[{"delta":{"content":"lo"},"finish_reason":"stop"}]}""",
            ),
        )
        val events = engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()

        assertEquals(listOf(ChatEvent.Token("Hel"), ChatEvent.Token("lo"), ChatEvent.Done), events)
        val rec = server.takeRequest()
        assertEquals("POST", rec.method)
        assertEquals("/api/chat/completions", rec.url.encodedPath)
        assertEquals(cfId, rec.headers["CF-Access-Client-Id"])
        assertEquals(cfSecret, rec.headers["CF-Access-Client-Secret"])
        assertEquals("Bearer $apiKey", rec.headers["Authorization"])
        val body = rec.body!!.utf8()
        assertTrue(body.contains("\"stream\":true"))
        assertTrue(body.contains("\"model\":\"llama3\""))
        assertFalse(body.contains("\"tools\""))
    }

    @Test fun health_check_uses_models_endpoint_with_headers() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body("""{"data":[{"id":"llama3","name":"Llama 3"}]}""").build())
        assertTrue(engine().available())
        val rec = server.takeRequest()
        assertEquals("GET", rec.method)
        assertEquals("/api/models", rec.url.encodedPath)
        assertEquals(cfId, rec.headers["CF-Access-Client-Id"])
        assertEquals(cfSecret, rec.headers["CF-Access-Client-Secret"])
        assertEquals("Bearer $apiKey", rec.headers["Authorization"])
    }

    @Test fun access_block_reports_status_code() = runTest {
        server.enqueue(MockResponse.Builder().code(403).build())
        val r = engine().testConnection()
        assertEquals(403, r.httpCode)
        assertFalse(r.ok)
    }

    @Test fun access_redirect_is_reported_as_access_rejection_not_parse_error() = runTest {
        server.enqueue(
            MockResponse.Builder().code(302)
                .addHeader("Location", "https://example.cloudflareaccess.com/cdn-cgi/access/login")
                .build(),
        )
        server.enqueue(
            MockResponse.Builder().code(200).addHeader("Content-Type", "text/html")
                .body("<html>Sign in</html>").build(),
        )
        val e = engine()
        val events = e.stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals(ChatEvent.Error(OwuiEngine.ACCESS_REJECTED), events.single())
        val r = e.testConnection()
        assertEquals(OwuiEngine.ACCESS_REJECTED, r.message)
        assertFalse(r.ok)
    }

    @Test fun lists_models_with_long_ids() = runTest {
        server.enqueue(
            MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(
                """{"data":[{"id":"hf.co/org/Model-GGUF:Q4_K_M","name":"Model"},{"id":"rex-casino"}]}""",
            ).build(),
        )
        val ids = engine().listModels().map { it.id }
        assertEquals(listOf("hf.co/org/Model-GGUF:Q4_K_M", "rex-casino"), ids)
    }

    @Test fun http_error_becomes_error_event() = runTest {
        server.enqueue(MockResponse.Builder().code(502).build())
        val events = engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertTrue(events.single() is ChatEvent.Error)
    }

    @Test fun tool_call_round_trip_runs_on_device_tool() = runTest {
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","type":"function","function":{"name":"get_time","arguments":""}}]}}]}""",
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""",
            ),
        )
        server.enqueue(sse("""{"choices":[{"delta":{"content":"It is noon."}}]}"""))
        val ran = mutableListOf<String>()
        val events = engine { name, args -> ran += "$name $args"; "12:00" }
            .stream(listOf(ChatMsg(Role.USER, "what time is it")), LocalTools.specs)
            .toList()

        assertEquals(listOf("get_time {}"), ran)
        assertEquals(ChatEvent.ToolCall("c1", "get_time", "{}"), events[0])
        assertEquals(ChatEvent.Token("It is noon."), events[1])
        assertEquals(ChatEvent.Done, events.last())

        val first = server.takeRequest().body!!.utf8()
        assertTrue(first.contains("\"tools\""))
        assertTrue(first.contains("\"set_timer\""))
        val secondReq = server.takeRequest()
        assertEquals(cfSecret, secondReq.headers["CF-Access-Client-Secret"])
        val second = secondReq.body!!.utf8()
        assertTrue(second.contains("\"tool_call_id\":\"c1\""))
        assertTrue(second.contains("\"content\":\"12:00\""))
    }
}
