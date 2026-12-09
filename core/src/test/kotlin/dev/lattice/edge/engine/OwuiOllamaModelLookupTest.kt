package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.coroutines.cancellation.CancellationException

/**
 * How OwuiEngine learns whether the chat model is served by Ollama, which decides whether the
 * Ollama-only params (top_k, repeat_penalty, think) are sent. A failed /api/models read is not
 * retried until OLLAMA_LOOKUP_RETRY_MS has passed; a successful read that does not list the model
 * as Ollama is remembered.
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

    private fun engine(configProvider: suspend () -> OwuiConfig? = { config() }) = OwuiEngine(
        optionsProvider = { GenerationOptions(topK = 12) },
        configProvider = configProvider,
        clock = { now },
        toolRunner = null,
        pollIntervalMs = 1,
        client = OwuiEngine.defaultClient().newBuilder()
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
        now += OwuiEngine.OLLAMA_LOOKUP_RETRY_MS - 1
        noServerTools()
        server.enqueue(sseOk())
        chat(e, "hi again")
        server.takeRequest() // tool ids lookup
        val next = server.takeRequest()
        assertEquals("/api/chat/completions", next.url.encodedPath)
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
        val e = engine { if (++reads == 2) throw CancellationException("cancelled") else config() }
        noServerTools()
        server.enqueue(sseOk())
        var thrown: Throwable? = null
        try { chat(e, "hi") } catch (t: CancellationException) { thrown = t }
        assertNotNull("cancellation was swallowed", thrown)
        assertEquals(2, reads)
        assertEquals("only the tool ids lookup reached the server", 1, server.requestCount)
    }
}
