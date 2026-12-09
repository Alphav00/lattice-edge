package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * How OwuiEngine learns whether the chat model is served by Ollama, which decides whether the
 * Ollama-only params (top_k, repeat_penalty, think) are sent. A failed /api/models read is not
 * retried until OLLAMA_LOOKUP_RETRY_MS has passed, the clock goes back or any list read succeeds;
 * a lookup slower than the lookup timeout counts as failed. A successful read that does not list
 * the model as Ollama is remembered.
 */
class OwuiOllamaModelLookupTest {
    private lateinit var server: MockWebServer
    private var now = 1_000L

    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.close() }

    private fun config() = OwuiConfig(
        baseUrl = server.url("/").toString().trimEnd('/').replace("http://", "https://"),
        cfClientId = "test-id", cfClientSecret = "test-secret", apiKey = "test-key", model = "llama3",
    )

    private fun engine(
        lookupTimeoutMs: Long = OwuiEngine.OLLAMA_LOOKUP_TIMEOUT_MS,
        configProvider: suspend () -> OwuiConfig? = { config() },
    ) = OwuiEngine(
        optionsProvider = { GenerationOptions(topK = 12) },
        configProvider = configProvider,
        clock = { now },
        toolRunner = null,
        pollIntervalMs = 1,
        ollamaLookupTimeoutMs = lookupTimeoutMs,
        // A short read timeout so a test whose queue runs dry fails in seconds, not minutes.
        client = OwuiEngine.defaultClient().newBuilder()
            .readTimeout(5, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request()
                chain.proceed(req.newBuilder().url(req.url.newBuilder().scheme("http").build()).build())
            }.build(),
    )

    private fun json(code: Int, body: String) = MockResponse.Builder().code(code)
        .addHeader("Content-Type", "application/json").body(body).build()

    private fun sseOk() = MockResponse.Builder().code(200).addHeader("Content-Type", "text/event-stream")
        .body("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\ndata: [DONE]\n\n").build()

    private fun noServerTools() = server.enqueue(json(200, """{"id":"llama3","meta":{"toolIds":[]}}"""))

    private suspend fun chat(e: OwuiEngine, text: String) {
        e.stream(listOf(ChatMsg(Role.USER, text)), emptyList()).toList()
    }

    @Test fun failed_models_lookup_sends_openai_safe_params_for_that_chat() = runTest {
        val e = engine()
        noServerTools()
        server.enqueue(json(502, """{"detail":"bad gateway"}"""))
        server.enqueue(sseOk())
        chat(e, "hi")
        server.takeRequest() // tool ids lookup
        assertEquals("/api/models", server.takeRequest().url.encodedPath)
        val body = server.takeRequest().body!!.utf8()
        assertFalse(body, body.contains("top_k"))
    }

    @Test fun chat_inside_the_retry_window_skips_the_lookup_after_a_failure() = runTest {
        val e = engine()
        // Chat 1: /api/models fails once (502).
        noServerTools()
        server.enqueue(json(502, """{"detail":"bad gateway"}"""))
        server.enqueue(sseOk())
        chat(e, "hi")
        repeat(3) { server.takeRequest() }

        // Chat 2, just inside the window: straight to the chat call, still OpenAI-safe params.
        // The second sseOk is a fallback: if the window were broken, the lookup would take the
        // first one and the chat the second, so the test fails on the path below instead of hanging.
        now += OwuiEngine.OLLAMA_LOOKUP_RETRY_MS - 1
        noServerTools()
        server.enqueue(sseOk())
        server.enqueue(sseOk())
        chat(e, "hi again")
        server.takeRequest() // tool ids lookup
        val next = server.takeRequest()
        assertEquals("chat inside the window looked up the model again", "/api/chat/completions", next.url.encodedPath)
        val body = next.body!!.utf8()
        assertFalse(body, body.contains("top_k"))
    }

    @Test fun next_chat_after_the_retry_window_looks_up_the_model_again() = runTest {
        val e = engine()
        // Chat 1: /api/models fails once (502); the chat itself works.
        noServerTools()
        server.enqueue(json(502, """{"detail":"bad gateway"}"""))
        server.enqueue(sseOk())
        chat(e, "hi")
        repeat(3) { server.takeRequest() }

        // Chat 2, once the window has passed: /api/models now answers that llama3 is served by Ollama.
        now += OwuiEngine.OLLAMA_LOOKUP_RETRY_MS
        noServerTools()
        server.enqueue(json(200, """{"data":[{"id":"llama3","name":"Llama 3","owned_by":"ollama"}]}"""))
        server.enqueue(sseOk())
        chat(e, "hi again")
        server.takeRequest() // tool ids lookup
        assertEquals("second chat never looked up the model again", "/api/models", server.takeRequest().url.encodedPath)
        val body = server.takeRequest().body!!.utf8()
        assertTrue(body, body.contains("\"top_k\":12"))
    }

    @Test fun successful_model_list_after_a_failure_ends_the_window() = runTest {
        val e = engine()
        // Chat 1: /api/models fails once (502).
        noServerTools()
        server.enqueue(json(502, """{"detail":"bad gateway"}"""))
        server.enqueue(sseOk())
        chat(e, "hi")
        repeat(3) { server.takeRequest() }

        // Another caller (the model picker) loads the list; it does not name llama3.
        server.enqueue(json(200, """{"data":[{"id":"other","name":"Other","owned_by":"openai"}]}"""))
        e.listModels()
        server.takeRequest()

        // Chat 2, still inside the old window: the window is gone, so llama3 is looked up now.
        now += 1
        noServerTools()
        server.enqueue(json(200, """{"data":[{"id":"llama3","name":"Llama 3","owned_by":"ollama"}]}"""))
        server.enqueue(sseOk())
        chat(e, "hi again")
        server.takeRequest() // tool ids lookup
        assertEquals("a successful list did not end the window", "/api/models", server.takeRequest().url.encodedPath)
        val body = server.takeRequest().body!!.utf8()
        assertTrue(body, body.contains("\"top_k\":12"))
    }

    @Test fun clock_set_backwards_retries_the_lookup_at_once() = runTest {
        val e = engine()
        // Chat 1: /api/models fails once (502).
        noServerTools()
        server.enqueue(json(502, """{"detail":"bad gateway"}"""))
        server.enqueue(sseOk())
        chat(e, "hi")
        repeat(3) { server.takeRequest() }

        // The wall clock jumps back before the failure: the wait ends at once.
        now -= 5_000
        noServerTools()
        server.enqueue(json(200, """{"data":[{"id":"llama3","name":"Llama 3","owned_by":"ollama"}]}"""))
        server.enqueue(sseOk())
        chat(e, "hi again")
        server.takeRequest() // tool ids lookup
        assertEquals("a backward clock jump kept the window", "/api/models", server.takeRequest().url.encodedPath)
        val body = server.takeRequest().body!!.utf8()
        assertTrue(body, body.contains("\"top_k\":12"))
    }

    @Test fun hanging_lookup_times_out_and_counts_as_a_failure() = runTest {
        val e = engine(lookupTimeoutMs = 200)
        // Chat 1: /api/models answers only after 10 s, far past the 200 ms lookup limit.
        noServerTools()
        server.enqueue(
            MockResponse.Builder().headersDelay(10, TimeUnit.SECONDS).code(200)
                .addHeader("Content-Type", "application/json")
                .body("""{"data":[{"id":"llama3","name":"Llama 3","owned_by":"ollama"}]}""").build(),
        )
        server.enqueue(sseOk())
        val started = System.nanoTime()
        chat(e, "hi")
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("chat waited $tookMs ms for the lookup", tookMs < 5_000)
        server.takeRequest() // tool ids lookup
        assertEquals("/api/models", server.takeRequest().url.encodedPath)
        val first = server.takeRequest().body!!.utf8()
        assertFalse(first, first.contains("top_k"))

        // Chat 2, inside the window: the timeout counted as a failure, so no new lookup.
        now += 1
        noServerTools()
        server.enqueue(sseOk())
        server.enqueue(sseOk()) // fallback, see chat_inside_the_retry_window_skips_the_lookup_after_a_failure
        chat(e, "hi again")
        server.takeRequest() // tool ids lookup
        assertEquals("timed-out lookup did not start the window", "/api/chat/completions", server.takeRequest().url.encodedPath)
    }

    @Test fun model_not_listed_as_ollama_is_remembered_and_not_looked_up_again() = runTest {
        val e = engine()
        // Chat 1: /api/models loads and lists llama3 under another owner.
        noServerTools()
        server.enqueue(json(200, """{"data":[{"id":"llama3","name":"Llama 3","owned_by":"openai"}]}"""))
        server.enqueue(sseOk())
        chat(e, "hi")
        repeat(3) { server.takeRequest() }

        // Chat 2: goes straight to the chat call, still without Ollama-only params.
        noServerTools()
        server.enqueue(sseOk())
        chat(e, "hi again")
        server.takeRequest() // tool ids lookup
        val next = server.takeRequest()
        assertEquals("/api/chat/completions", next.url.encodedPath)
        val body = next.body!!.utf8()
        assertFalse(body, body.contains("top_k"))
    }

    @Test fun cancellation_during_the_lookup_propagates_and_sends_no_chat() = runTest {
        // The engine reads the config once in stream() and again in listModels(); cancel the second read.
        var reads = 0
        val e = engine(configProvider = { if (++reads == 2) throw CancellationException("cancelled") else config() })
        noServerTools()
        server.enqueue(sseOk())
        var thrown: Throwable? = null
        try { chat(e, "hi") } catch (t: CancellationException) { thrown = t }
        assertNotNull("cancellation was swallowed", thrown)
        assertEquals(2, reads)
        assertEquals("only the tool ids lookup reached the server", 1, server.requestCount)
    }
}
