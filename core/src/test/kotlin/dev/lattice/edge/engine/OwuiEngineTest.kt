package dev.lattice.edge.engine

import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flowOn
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
import org.junit.Assert.assertNotNull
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

    private val store = InMemoryOwuiChatStore()
    private var session = "s1"

    private var options = GenerationOptions()

    private fun engine(runner: ToolRunner? = null, sendPhoneTools: Boolean = false) = OwuiEngine(
        optionsProvider = { options },
        configProvider = { config() },
        toolRunner = runner,
        sendPhoneToolsToOwui = { sendPhoneTools },
        sessionIdProvider = { session },
        chatStore = store,
        pollIntervalMs = 1,
        client = OwuiEngine.defaultClient().newBuilder()
            .addInterceptor { chain ->
                val req = chain.request()
                chain.proceed(req.newBuilder().url(req.url.newBuilder().scheme("http").build()).build())
            }.build(),
    )

    private fun jsonResp(body: String) = MockResponse.Builder().code(200)
        .addHeader("Content-Type", "application/json").body(body).build()

    /** Model with no attached tools: engine uses plain streaming. */
    private fun noTools() = server.enqueue(jsonResp("""{"id":"llama3","meta":{"toolIds":[]}}"""))

    /** What real OpenAI-style servers send first: the role, with empty content. */
    private val roleChunk =
        """{"id":"x","object":"chat.completion.chunk","model":"m","choices":[{"index":0,"delta":{"role":"assistant","content":""}}]}"""

    private fun sse(vararg data: String) = MockResponse.Builder()
        .code(200)
        .addHeader("Content-Type", "text/event-stream")
        .body(data.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n")
        .build()

    @Test fun chat_request_carries_access_and_bearer_headers_and_streams() = runTest {
        noTools()
        server.enqueue(
            sse(
                roleChunk,
                """{"choices":[{"delta":{"content":"Hel"}}]}""",
                """{"choices":[{"delta":{"content":"lo"},"finish_reason":"stop"}]}""",
            ),
        )
        val events = engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals("/api/v1/models/model", server.takeRequest().url.encodedPath)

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
        noTools()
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
        val events = engine({ name, args -> ran += "$name $args"; "12:00" }, sendPhoneTools = true)
            .stream(listOf(ChatMsg(Role.USER, "what time is it")), LocalTools.specs)
            .toList()

        assertEquals(listOf("get_time {}"), ran)
        assertEquals(ChatEvent.ToolCall("c1", "get_time", "{}"), events[0])
        assertEquals(ChatEvent.ToolResult("c1", "get_time", "12:00"), events[1])
        assertEquals(ChatEvent.Token("It is noon."), events[2])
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

    /**
     * A server that asks for a tool on every reply. Each tool round that runs must have its
     * result sent back to the model; a round with no request left to carry it must not run.
     */
    @Test fun tool_loop_runs_no_round_whose_result_is_never_sent() = runTest {
        val max = OwuiEngine.MAX_TOOL_ROUNDS
        repeat(max + 2) { i ->
            server.enqueue(sse(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c$i","type":"function","function":{"name":"get_time","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""",
            ))
        }
        val ran = mutableListOf<String>()
        val events = engine({ _, _ -> ran += "run"; "12:00" }, sendPhoneTools = true)
            .stream(listOf(ChatMsg(Role.USER, "loop")), LocalTools.specs).toList()

        val runIds = events.filterIsInstance<ChatEvent.ToolResult>().map { it.id }
        assertEquals(ran.size, runIds.size)
        assertTrue("tool rounds run=${ran.size}, max=$max", ran.size <= max)
        val bodies = List(server.requestCount) { server.takeRequest().body!!.utf8() }
        assertEquals("tool rounds run", max, ran.size)
        assertEquals("chat requests sent", max + 1, bodies.size)
        runIds.forEach { id ->
            val i = id.removePrefix("c").toInt()
            assertTrue("result of $id never sent (requests=${bodies.size})", i + 1 < bodies.size)
            assertTrue("request ${i + 1} lacks result of $id", bodies[i + 1].contains("\"tool_call_id\":\"$id\""))
        }
        assertEquals(ChatEvent.Error("Stopped after ${ran.size} tool rounds"), events.last())
    }

    @Test fun phone_tools_not_sent_to_owui_by_default() = runTest {
        noTools()
        server.enqueue(sse("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""))
        engine({ _, _ -> "x" }).stream(listOf(ChatMsg(Role.USER, "set a timer")), LocalTools.specs).toList()
        server.takeRequest()
        val body = server.takeRequest().body!!.utf8()
        assertFalse(body.contains("\"tools\""))
        assertFalse(body.contains("set_timer"))
    }

    @Test fun memory_block_goes_alone_in_one_system_message_without_the_identity_line() = runTest {
        noTools()
        server.enqueue(sse("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""))
        val history = listOf(ChatMsg(Role.SYSTEM, "MEM-BLOCK", memory = true), ChatMsg(Role.USER, "what's my name?"))
        engine().stream(history, emptyList()).toList()
        server.takeRequest()
        val body = server.takeRequest().body!!.utf8()
        assertEquals(body, 1, Regex("\"role\":\"system\"").findAll(body).count())
        assertTrue(body, body.contains("\"role\":\"system\",\"content\":\"MEM-BLOCK\""))
        assertFalse(body, body.contains("Lattice Edge"))
    }

    @Test fun memory_block_follows_chis_prompt_in_one_system_message() = runTest {
        noTools()
        server.enqueue(sse("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""))
        val history = listOf(
            ChatMsg(Role.SYSTEM, "CHI-PROMPT"),
            ChatMsg(Role.SYSTEM, "MEM-BLOCK", memory = true),
            ChatMsg(Role.USER, "hi"),
        )
        engine().stream(history, emptyList()).toList()
        server.takeRequest()
        val body = server.takeRequest().body!!.utf8()
        assertEquals(body, 1, Regex("\"role\":\"system\"").findAll(body).count())
        assertTrue(body, body.contains("CHI-PROMPT\\n\\nMEM-BLOCK"))
        assertFalse(body, body.contains("Lattice Edge"))
    }

    @Test fun without_memory_the_history_goes_as_is_with_no_identity_line() = runTest {
        noTools()
        server.enqueue(sse("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""))
        engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        server.takeRequest()
        val body = server.takeRequest().body!!.utf8()
        assertFalse(body, body.contains("\"role\":\"system\""))
        assertFalse(body, body.contains("Lattice Edge"))

        noTools()
        server.enqueue(sse("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""))
        engine().stream(listOf(ChatMsg(Role.SYSTEM, "P"), ChatMsg(Role.USER, "hi")), emptyList()).toList()
        server.takeRequest()
        val body2 = server.takeRequest().body!!.utf8()
        assertEquals(body2, 1, Regex("\"role\":\"system\"").findAll(body2).count())
        assertTrue(body2, body2.contains("\"role\":\"system\",\"content\":\"P\""))
    }

    private fun enqueueServerTurn(chatId: String, newChat: Boolean, reply: String, asstIdHolder: () -> String) {
        server.enqueue(jsonResp("""{"id":"rex","meta":{"toolIds":["terminal","server:mcp:lattice"]}}"""))
        if (newChat) server.enqueue(jsonResp("""{"id":"$chatId"}""")) else server.enqueue(jsonResp("""{"id":"$chatId"}"""))
        server.enqueue(jsonResp("""{"status":true,"task_ids":["t1"],"chat_id":"$chatId"}"""))
        server.enqueue(jsonResp("""{"task_ids":["t1"]}"""))
        server.enqueue(jsonResp("""{"task_ids":[]}"""))
    }

    private fun chatWith(asstId: String, reply: String) =
        jsonResp("""{"id":"c9","chat":{"history":{"messages":{"$asstId":{"content":"$reply"}}}}}""")

    @Test fun server_tools_turn_sends_ids_and_reuses_chat() = runTest {
        val e = engine()
        // Turn 1: new chat.
        enqueueServerTurn("c9", newChat = true, reply = "done1") { "" }
        val job = backgroundScope.async(kotlinx.coroutines.Dispatchers.IO) { e.stream(listOf(ChatMsg(Role.USER, "ls my drive")), LocalTools.specs).toList() }
        assertEquals("/api/v1/models/model", server.takeRequest().url.encodedPath)
        val create = server.takeRequest()
        assertEquals("/api/v1/chats/new", create.url.encodedPath)
        val comp = server.takeRequest()
        assertEquals("/api/chat/completions", comp.url.encodedPath)
        val body = comp.body!!.utf8()
        assertFalse(body.contains("\"tools\""))
        assertTrue(body.contains("\"tool_ids\":[\"terminal\",\"server:mcp:lattice\"]"))
        assertTrue(body.contains("\"chat_id\":\"c9\""))
        assertTrue(body.contains("\"session_id\":\"lattice-edge-s1\""))
        val asstId = Regex("\"id\":\"([0-9a-f-]{36})\",\"user_message\"").find(body)!!.groupValues[1]
        assertTrue(body.contains("\"user_message\":{"))
        assertEquals(cfSecret, comp.headers["CF-Access-Client-Secret"])
        server.takeRequest(); server.takeRequest() // two task polls
        server.enqueue(chatWith(asstId, "done1"))
        val events = job.await()
        assertEquals(listOf(ChatEvent.Working("Open WebUI is running tools"), ChatEvent.Token("done1"), ChatEvent.Done), events)
        assertEquals("/api/v1/chats/c9", server.takeRequest().url.encodedPath)

        // Turn 2: same session reuses chat c9 (update, not new).
        enqueueServerTurn("c9", newChat = false, reply = "done2") { "" }
        val job2 = backgroundScope.async(kotlinx.coroutines.Dispatchers.IO) { e.stream(listOf(ChatMsg(Role.USER, "again")), emptyList()).toList() }
        server.takeRequest()
        val upd = server.takeRequest()
        assertEquals("/api/v1/chats/c9", upd.url.encodedPath)
        assertTrue(upd.body!!.utf8().contains("\"parentId\":\"$asstId\""))
        val comp2 = server.takeRequest().body!!.utf8()
        assertTrue(comp2.contains("\"chat_id\":\"c9\""))
        val asst2 = Regex("\"id\":\"([0-9a-f-]{36})\",\"user_message\"").find(comp2)!!.groupValues[1]
        server.takeRequest(); server.takeRequest()
        server.enqueue(chatWith(asst2, "done2"))
        assertEquals(ChatEvent.Token("done2"), job2.await()[1])
        assertEquals(OwuiChatLink("c9", asst2), store.get("s1"))
    }

    /** Keyboard (ephemeral): plain completion only, never the /api/v1/chats endpoints or the model lookup. */
    @Test fun ephemeral_request_never_touches_chats() = runTest {
        server.enqueue(sse("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""))
        val events = engine().stream(listOf(ChatMsg(Role.USER, "polish this")), emptyList())
            .flowOn(OwuiEphemeral).toList()
        assertEquals(listOf(ChatEvent.Token("ok"), ChatEvent.Done), events)
        assertEquals(1, server.requestCount)
        val req = server.takeRequest()
        assertEquals("/api/chat/completions", req.url.encodedPath)
        val body = req.body!!.utf8()
        assertFalse(body.contains("chat_id")); assertFalse(body.contains("session_id"))
        assertEquals(null, store.get("s1"))
    }

    @Test fun server_tools_path_emits_working_first() = runTest {
        server.enqueue(jsonResp("""{"id":"rex","meta":{"toolIds":["t"]}}"""))
        server.enqueue(MockResponse.Builder().code(500).build())
        val events = engine().stream(listOf(ChatMsg(Role.USER, "x")), emptyList()).toList()
        assertTrue(events.first() is ChatEvent.Working)
        assertTrue(events.last() is ChatEvent.Error)
    }

    /**
     * ChatEngine.stream: tools is empty when tools are not wanted for this engine. A tool call
     * the server sends anyway must not run on the phone.
     */
    @Test fun tool_calls_are_not_run_when_no_tools_were_offered() = runTest {
        noTools()
        server.enqueue(sse(
            """{"choices":[{"delta":{"content":"ok"}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"set_timer","arguments":"{\"seconds\":5}"}}]}}]}""",
        ))
        // Answer to the follow-up request the engine would make after running the tool.
        server.enqueue(sse("""{"choices":[{"delta":{"content":" more"}}]}"""))
        var runs = 0
        val events = engine(runner = { _, _ -> runs++; "ok" }, sendPhoneTools = false)
            .stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals(0, runs)
        assertTrue(events.none { it is ChatEvent.ToolCall })
        assertEquals(listOf(ChatEvent.Token("ok"), ChatEvent.Done), events)
    }

    /** A reply that is only an unrequested tool call is an error, so the router can fall back. */
    @Test fun unrequested_tool_call_with_no_text_is_an_error() = runTest {
        noTools()
        server.enqueue(sse(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"get_time","arguments":"{}"}}]}}]}""",
        ))
        server.enqueue(sse("""{"choices":[{"delta":{"content":"later"}}]}"""))
        var runs = 0
        // As the router calls it with tools on: specs offered, but phone tools are off for OWUI.
        val events = engine(runner = { _, _ -> runs++; "ok" }, sendPhoneTools = false)
            .stream(listOf(ChatMsg(Role.USER, "time?")), LocalTools.specs).toList()
        assertEquals(0, runs)
        val err = events.single() as ChatEvent.Error
        assertTrue(err.message, err.message.contains("get_time"))
        assertEquals("model lookup and one chat call, no follow-up", 2, server.requestCount)
    }

    /**
     * FallbackPolicy: waitMillis is how long to wait for first output before falling back. An
     * Open WebUI that accepts the request and then sends nothing must not hold the chat until
     * the HTTP read gives up.
     */
    @Test fun stalled_owui_falls_back_within_wait() = kotlinx.coroutines.runBlocking {
        noTools()
        server.enqueue(
            MockResponse.Builder().headersDelay(8, java.util.concurrent.TimeUnit.SECONDS)
                .addHeader("Content-Type", "text/event-stream").body("data: [DONE]\n\n").build(),
        )
        val local = object : ChatEngine {
            override val id = dev.lattice.edge.model.EngineId.NANO
            override suspend fun available() = true
            override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>) =
                kotlinx.coroutines.flow.flowOf(ChatEvent.Token("local"), ChatEvent.Done)
        }
        val router = dev.lattice.edge.router.Router(
            engines = mapOf(dev.lattice.edge.model.EngineId.OWUI to engine(), local.id to local),
            network = { true }, tools = LocalTools.specs,
        )
        val start = System.nanoTime()
        var fellBackMs = -1L
        router.run(
            dev.lattice.edge.router.RouteRequest(
                listOf(ChatMsg(Role.USER, "hello")),
                fallback = dev.lattice.edge.router.FallbackPolicy(pin = dev.lattice.edge.model.EngineId.OWUI, waitMillis = 500),
            ),
        ).collect {
            if (it is dev.lattice.edge.router.RouterEvent.FellBack && fellBackMs < 0) {
                fellBackMs = (System.nanoTime() - start) / 1_000_000
                assertTrue(it.reason, it.reason.contains("no reply within 500 ms"))
            }
        }
        assertTrue("fell back after $fellBackMs ms, wanted about 500 ms", fellBackMs in 0..3_000)
    }

    /**
     * The app path first asks OWUI for the model's tool ids. An Open WebUI that stalls on that
     * lookup must fall back within the wait too, not when the HTTP read gives up.
     */
    @Test fun stalled_model_lookup_falls_back_within_wait() = kotlinx.coroutines.runBlocking {
        server.enqueue(
            MockResponse.Builder().headersDelay(8, java.util.concurrent.TimeUnit.SECONDS)
                .addHeader("Content-Type", "application/json").body("""{"id":"llama3","meta":{"toolIds":[]}}""").build(),
        )
        val local = object : ChatEngine {
            override val id = dev.lattice.edge.model.EngineId.NANO
            override suspend fun available() = true
            override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>) =
                kotlinx.coroutines.flow.flowOf(ChatEvent.Token("local"), ChatEvent.Done)
        }
        val router = dev.lattice.edge.router.Router(
            engines = mapOf(dev.lattice.edge.model.EngineId.OWUI to engine(), local.id to local),
            network = { true }, tools = LocalTools.specs,
        )
        val start = System.nanoTime()
        var fellBackMs = -1L
        router.run(
            dev.lattice.edge.router.RouteRequest(
                listOf(ChatMsg(Role.USER, "hello")),
                fallback = dev.lattice.edge.router.FallbackPolicy(pin = dev.lattice.edge.model.EngineId.OWUI, waitMillis = 500),
            ),
        ).collect {
            if (it is dev.lattice.edge.router.RouterEvent.FellBack && fellBackMs < 0) {
                fellBackMs = (System.nanoTime() - start) / 1_000_000
                assertTrue(it.reason, it.reason.contains("no reply within 500 ms"))
            }
        }
        assertTrue("fell back after $fellBackMs ms, wanted about 500 ms", fellBackMs in 0..3_000)
    }

    /** Stop while Open WebUI runs tools: a stalled task poll must not hold the cancel until the read gives up. */
    @Test fun stop_during_stalled_server_tools_poll_ends_promptly() = kotlinx.coroutines.runBlocking {
        server.enqueue(jsonResp("""{"id":"rex","meta":{"toolIds":["terminal"]}}"""))
        server.enqueue(jsonResp("""{"id":"c_stall"}"""))
        server.enqueue(jsonResp("""{"status":true,"task_id":"t1"}"""))
        server.enqueue(
            MockResponse.Builder().headersDelay(8, java.util.concurrent.TimeUnit.SECONDS)
                .addHeader("Content-Type", "application/json").body("""{"task_ids":[]}""").build(),
        )
        val working = kotlinx.coroutines.CompletableDeferred<Unit>()
        val job = launch(kotlinx.coroutines.Dispatchers.IO) {
            engine().stream(listOf(ChatMsg(Role.USER, "ls my drive")), emptyList()).collect {
                if (it is ChatEvent.Working) working.complete(Unit)
            }
        }
        kotlinx.coroutines.withTimeout(5_000) { working.await() }
        // Model lookup, new chat, completion ack, then the stalled poll.
        repeat(4) { i -> assertNotNull("request ${i + 1} of 4", server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)) }
        val start = System.nanoTime()
        job.cancel()
        job.join()
        val stopMs = (System.nanoTime() - start) / 1_000_000
        assertTrue("stop took $stopMs ms, wanted well under the stalled read", stopMs < 3_000)
    }

    @Test fun server_tools_pending_queued_returns_working_and_done_without_error() = runTest {
        server.enqueue(jsonResp("""{"id":"rex","meta":{"toolIds":["terminal"]}}"""))
        server.enqueue(jsonResp("""{"id":"c_queued"}"""))
        server.enqueue(jsonResp("""{"status":true,"task_ids":["t_q1"],"chat_id":"c_queued"}"""))
        server.enqueue(jsonResp("""{"task_ids":["t_q1"]}"""))

        val e = OwuiEngine(
            configProvider = { config() },
            toolRunner = null,
            sendPhoneToolsToOwui = { false },
            sessionIdProvider = { "s_q" },
            chatStore = store,
            pollIntervalMs = 10,
            // Deadline already past at the first task check, so the turn always ends queued. A small
            // positive value raced the wall clock: a fast local GET polled again and hung on the
            // empty MockWebServer queue until runTest's 1-minute timeout.
            pollTimeoutMs = -1,
            client = OwuiEngine.defaultClient().newBuilder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    chain.proceed(req.newBuilder().url(req.url.newBuilder().scheme("http").build()).build())
                }.build(),
        )
        val events = e.stream(listOf(ChatMsg(Role.USER, "run long job")), emptyList()).toList()
        assertEquals(3, events.size)
        assertTrue(events[0] is ChatEvent.Working)
        assertTrue(events[1] is ChatEvent.Working)
        assertTrue((events[1] as ChatEvent.Working).note.contains("queued"))
        assertEquals(ChatEvent.Done, events[2])
    }

    /**
     * Open WebUI finished its tasks but saved an empty assistant message: that is no answer, so
     * the engine reports an error and the router falls back instead of ending on a blank reply.
     */
    @Test fun server_tools_empty_reply_is_an_error_and_falls_back() = kotlinx.coroutines.runBlocking {
        enqueueServerTurn("c_empty", newChat = true, reply = "") { "" }
        val local = object : ChatEngine {
            override val id = dev.lattice.edge.model.EngineId.NANO
            override suspend fun available() = true
            override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>) =
                kotlinx.coroutines.flow.flowOf(ChatEvent.Token("local"), ChatEvent.Done)
        }
        val router = dev.lattice.edge.router.Router(
            engines = mapOf(dev.lattice.edge.model.EngineId.OWUI to engine(), local.id to local),
            network = { true }, tools = LocalTools.specs,
        )
        val job = async(kotlinx.coroutines.Dispatchers.IO) {
            router.run(
                dev.lattice.edge.router.RouteRequest(
                    listOf(ChatMsg(Role.USER, "ls my drive")),
                    fallback = dev.lattice.edge.router.FallbackPolicy(pin = dev.lattice.edge.model.EngineId.OWUI, waitMillis = 10_000),
                ),
            ).toList()
        }
        // Requests before the completion call (model lookup, new chat) are skipped.
        var req = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)!!
        while (req.url.encodedPath != "/api/chat/completions") req = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)!!
        val asstId = Regex("\"id\":\"([0-9a-f-]{36})\",\"user_message\"").find(req.body!!.utf8())!!.groupValues[1]
        server.enqueue(chatWith(asstId, ""))
        val events = kotlinx.coroutines.withTimeout(10_000) { job.await() }
        val fell = events.filterIsInstance<dev.lattice.edge.router.RouterEvent.FellBack>().single()
        assertTrue(fell.reason, fell.reason.contains("empty"))
        val tokens = events.filterIsInstance<dev.lattice.edge.router.RouterEvent.Event>().map { it.event }
            .filterIsInstance<ChatEvent.Token>().map { it.text }
        assertEquals(listOf("local"), tokens)
        // The empty turn is not the parent of the next one.
        assertEquals(OwuiChatLink("c_empty", null), store.get("s1"))
    }

    @Test fun reasoning_and_thinking_deltas_emit_thinking_events() = runTest {
        noTools()
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"reasoning_content":"step 1 "}}]}""",
                """{"choices":[{"delta":{"thinking":"step 2"}}]}""",
                """{"choices":[{"delta":{"content":"Answer."},"finish_reason":"stop"}]}""",
            ),
        )
        val events = engine().stream(listOf(ChatMsg(Role.USER, "think")), emptyList()).toList()
        assertEquals(
            listOf(
                ChatEvent.Thinking("step 1 "),
                ChatEvent.Thinking("step 2"),
                ChatEvent.Token("Answer."),
                ChatEvent.Done,
            ),
            events,
        )
    }

    /** OpenAI-style servers may send "error": null on a normal chunk; that is not an error. */
    @Test fun streamed_null_error_field_does_not_abort_stream() = runTest {
        noTools()
        server.enqueue(
            sse(
                """{"error":null,"choices":[{"delta":{"content":"Hel"}}]}""",
                """{"error":null,"choices":[{"delta":{"content":"lo"},"finish_reason":"stop"}]}""",
            ),
        )
        val events = engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals(listOf(ChatEvent.Token("Hel"), ChatEvent.Token("lo"), ChatEvent.Done), events)
    }

    @Test fun full_json_null_error_field_does_not_abort_reply() = runTest {
        noTools()
        server.enqueue(jsonResp("""{"error":null,"choices":[{"message":{"content":"hi"}}]}"""))
        val events = engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals(listOf(ChatEvent.Token("hi"), ChatEvent.Done), events)
    }

    @Test fun streamed_error_object_still_becomes_error_event() = runTest {
        noTools()
        server.enqueue(sse("""{"error":{"message":"model not found"}}"""))
        val events = engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals(listOf(ChatEvent.Error("Open WebUI error: model not found")), events)
    }

    @Test fun streamed_error_object_without_message_falls_back_to_its_json() = runTest {
        noTools()
        server.enqueue(sse("""{"error":{"code":500}}"""))
        val events = engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals(listOf(ChatEvent.Error("Open WebUI error: {\"code\":500}")), events)
    }

    @Test fun full_json_error_string_still_becomes_error_event() = runTest {
        noTools()
        server.enqueue(jsonResp("""{"error":"rate limited"}"""))
        val events = engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        val err = events.single() as ChatEvent.Error
        assertTrue(err.message, err.message.startsWith("Open WebUI error: ") && err.message.contains("rate limited"))
    }

    /** A plain stream that only reasons, then stops for length: content never arrives. */
    private fun reasoningOnly() = sse(
        """{"choices":[{"delta":{"reasoning_content":"Let me think about"}}]}""",
        """{"choices":[{"delta":{},"finish_reason":"length"}]}""",
    )

    private val localNano = object : ChatEngine {
        override val id = dev.lattice.edge.model.EngineId.NANO
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>) =
            kotlinx.coroutines.flow.flowOf(ChatEvent.Token("local answer"), ChatEvent.Done)
    }

    /** No content is no answer: an error, like the server-tools path, so the router can fall back. */
    @Test fun plain_stream_with_no_content_is_an_error() = runTest {
        noTools()
        server.enqueue(reasoningOnly())
        val events = engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals(listOf(ChatEvent.Thinking("Let me think about"), ChatEvent.Error("Open WebUI reply was empty")), events)

        noTools()
        server.enqueue(sse())
        val bare = engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals(listOf(ChatEvent.Error("Open WebUI reply was empty")), bare)
    }

    @Test fun empty_owui_stream_falls_back_to_local() = kotlinx.coroutines.runBlocking {
        noTools()
        server.enqueue(reasoningOnly())
        val router = dev.lattice.edge.router.Router(
            mapOf(dev.lattice.edge.model.EngineId.OWUI to engine(), localNano.id to localNano), { true }, emptyList(),
        )
        val events = router.run(
            dev.lattice.edge.router.RouteRequest(
                listOf(ChatMsg(Role.USER, "hello")),
                fallback = dev.lattice.edge.router.FallbackPolicy(pin = dev.lattice.edge.model.EngineId.OWUI, waitMillis = 10_000),
            ),
        ).toList()
        val tokens = events.filterIsInstance<dev.lattice.edge.router.RouterEvent.Event>().map { it.event }
            .filterIsInstance<ChatEvent.Token>().map { it.text }
        assertEquals("events=$events", listOf("local answer"), tokens)
        val fell = events.filterIsInstance<dev.lattice.edge.router.RouterEvent.FellBack>().single()
        assertTrue(fell.reason, fell.reason.contains("empty"))
    }

    /** Keyboard: an empty reply must never be applyable, or Apply would replace the user's text with "". */
    @Test fun keyboard_candidate_from_empty_owui_reply_is_not_applyable() = kotlinx.coroutines.runBlocking {
        server.enqueue(reasoningOnly())
        // Cloud allowed, OWUI is the only engine (Gemini Nano not ready on this phone).
        val router = dev.lattice.edge.router.Router(mapOf(dev.lattice.edge.model.EngineId.OWUI to engine()), { true }, emptyList())
        val req = dev.lattice.edge.ime.ImeRouterPolicy.request("Polish the text.", "My whole carefully written sentence.", cloudAllowed = true)
            .copy(fallback = dev.lattice.edge.router.FallbackPolicy(waitMillis = 10_000))
        var cand = dev.lattice.edge.ime.Candidate()
        router.run(req).collect { cand = cand.on(it) }
        assertFalse("candidate done with empty text: Apply would erase the user's sentence ($cand)", cand.done && cand.text.isEmpty())
    }

    /** Guard: reasoning followed by real content still ends Done, even when cut off for length. */
    @Test fun stream_with_content_after_reasoning_still_ends_done() = runTest {
        noTools()
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"reasoning_content":"Let me think"}}]}""",
                """{"choices":[{"delta":{"content":"Short answer"},"finish_reason":"length"}]}""",
            ),
        )
        val events = engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals(listOf(ChatEvent.Thinking("Let me think"), ChatEvent.Token("Short answer"), ChatEvent.Done), events)
    }

    /**
     * Guard: after a phone tool has run, an empty final message still ends Done. An error here
     * would make the router fall back and run the tool a second time.
     */
    @Test fun empty_final_reply_after_tool_round_still_ends_done() = runTest {
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","type":"function","function":{"name":"set_timer","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""",
            ),
        )
        server.enqueue(sse())
        val ran = mutableListOf<String>()
        val events = engine({ name, _ -> ran += name; "timer set" }, sendPhoneTools = true)
            .stream(listOf(ChatMsg(Role.USER, "set a timer")), LocalTools.specs).toList()
        assertEquals(listOf("set_timer"), ran)
        assertEquals(ChatEvent.Done, events.last())
        assertTrue("events=$events", events.none { it is ChatEvent.Error })
    }
    /** Only whitespace left after a think block: realistic role chunk first, then "\n\n". */
    private fun whitespaceOnly() = sse(
        roleChunk,
        """{"id":"x","object":"chat.completion.chunk","model":"m","choices":[{"index":0,"delta":{"reasoning_content":"hmm"}}]}""",
        """{"id":"x","object":"chat.completion.chunk","model":"m","choices":[{"index":0,"delta":{"content":"\n\n"}}]}""",
        """{"id":"x","object":"chat.completion.chunk","model":"m","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""",
    )

    /** Whitespace-only content is no answer, as in the server-tools path (content.isBlank()). */
    @Test fun whitespace_only_stream_is_an_error() = runTest {
        noTools()
        server.enqueue(whitespaceOnly())
        val events = engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals(
            listOf(ChatEvent.Thinking("hmm"), ChatEvent.Token("\n\n"), ChatEvent.Error("Open WebUI reply was empty")),
            events,
        )
    }

    /**
     * The whitespace tokens reach the router before the error. On fallback the candidate and the
     * stored reply restart, so only the local answer is left and it is the one that ends done.
     */
    @Test fun whitespace_only_stream_falls_back_to_local_and_drops_the_whitespace() = kotlinx.coroutines.runBlocking {
        noTools()
        server.enqueue(whitespaceOnly())
        val router = dev.lattice.edge.router.Router(
            mapOf(dev.lattice.edge.model.EngineId.OWUI to engine(), localNano.id to localNano), { true }, emptyList(),
        )
        val events = router.run(
            dev.lattice.edge.router.RouteRequest(
                listOf(ChatMsg(Role.USER, "hello")),
                fallback = dev.lattice.edge.router.FallbackPolicy(pin = dev.lattice.edge.model.EngineId.OWUI, waitMillis = 10_000),
            ),
        ).toList()
        val fell = events.filterIsInstance<dev.lattice.edge.router.RouterEvent.FellBack>().single()
        assertTrue(fell.reason, fell.reason.contains("empty"))
        val tokensAfterFallback = events.dropWhile { it !is dev.lattice.edge.router.RouterEvent.FellBack }
            .filterIsInstance<dev.lattice.edge.router.RouterEvent.Event>().map { it.event }
            .filterIsInstance<ChatEvent.Token>().map { it.text }
        assertEquals("events=$events", listOf("local answer"), tokensAfterFallback)
        var cand = dev.lattice.edge.ime.Candidate()
        val tracker = dev.lattice.edge.router.ReplyTracker()
        events.forEach { cand = cand.on(it); tracker.on(it) }
        assertEquals(dev.lattice.edge.ime.Candidate("local answer", done = true), cand)
        assertEquals(dev.lattice.edge.router.StoredReply("local answer", null), tracker.finish())
    }

    /** Keyboard with OWUI only: a whitespace-only reply ends in an error, so Apply never gets "\n\n". */
    @Test fun keyboard_candidate_from_whitespace_owui_reply_is_not_applyable() = kotlinx.coroutines.runBlocking {
        server.enqueue(whitespaceOnly())
        val router = dev.lattice.edge.router.Router(mapOf(dev.lattice.edge.model.EngineId.OWUI to engine()), { true }, emptyList())
        val req = dev.lattice.edge.ime.ImeRouterPolicy.request("Polish the text.", "My whole carefully written sentence.", cloudAllowed = true)
            .copy(fallback = dev.lattice.edge.router.FallbackPolicy(waitMillis = 10_000))
        var cand = dev.lattice.edge.ime.Candidate()
        router.run(req).collect { cand = cand.on(it) }
        assertFalse("candidate done with blank text: Apply would erase the user's sentence ($cand)", cand.done && cand.text.isBlank())
    }

    /** The non-streaming application/json reply path: empty, null or blank content is an error too. */
    @Test fun full_json_reply_with_empty_or_blank_content_is_an_error() = runTest {
        noTools()
        server.enqueue(jsonResp("""{"choices":[{"message":{"role":"assistant","content":""}}]}"""))
        assertEquals(
            listOf(ChatEvent.Error("Open WebUI reply was empty")),
            engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList(),
        )

        noTools()
        server.enqueue(jsonResp("""{"choices":[{"message":{"role":"assistant","content":null}}]}"""))
        assertEquals(
            listOf(ChatEvent.Error("Open WebUI reply was empty")),
            engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList(),
        )

        noTools()
        server.enqueue(jsonResp("""{"choices":[{"message":{"role":"assistant","content":" \n\n"}}]}"""))
        assertEquals(
            listOf(ChatEvent.Token(" \n\n"), ChatEvent.Error("Open WebUI reply was empty")),
            engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList(),
        )
    }

    /** Guard: whitespace around real content is still a reply and ends Done. */
    @Test fun leading_whitespace_then_content_still_ends_done() = runTest {
        noTools()
        server.enqueue(
            sse(
                roleChunk,
                """{"choices":[{"delta":{"content":"\n\n"}}]}""",
                """{"choices":[{"delta":{"content":"Answer."},"finish_reason":"stop"}]}""",
            ),
        )
        val events = engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals(listOf(ChatEvent.Token("\n\n"), ChatEvent.Token("Answer."), ChatEvent.Done), events)
    }

    /**
     * Some OpenAI-compatible proxies put an object, not a string, in error.message. The engine must
     * still end with one ChatEvent.Error (ChatEngine contract) that shows the nested text, not throw
     * "Element class JsonObject is not a JsonPrimitive" out of the flow.
     */
    @Test fun streamed_error_with_object_message_becomes_error_event_not_exception() = runTest {
        noTools()
        server.enqueue(sse("""{"error":{"message":{"detail":"model not found"}}}"""))
        val events = runCatching { engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList() }
        assertTrue("stream threw instead of emitting Error: ${events.exceptionOrNull()}", events.isSuccess)
        assertEquals(listOf(ChatEvent.Error("Open WebUI error: model not found")), events.getOrThrow())
    }

    @Test fun full_json_error_with_object_message_becomes_error_event_not_exception() = runTest {
        noTools()
        server.enqueue(jsonResp("""{"error":{"message":{"message":"rate limited"}}}"""))
        val events = runCatching { engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList() }
        assertTrue("stream threw instead of emitting Error: ${events.exceptionOrNull()}", events.isSuccess)
        assertEquals(listOf(ChatEvent.Error("Open WebUI error: rate limited")), events.getOrThrow())
    }

    /** An object message with neither a message nor a detail string falls back to the object's JSON text. */
    @Test fun error_with_object_message_without_text_field_shows_the_object() = runTest {
        noTools()
        server.enqueue(jsonResp("""{"error":{"message":{"code":404}}}"""))
        val events = runCatching { engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList() }
        assertTrue("stream threw instead of emitting Error: ${events.exceptionOrNull()}", events.isSuccess)
        assertEquals(listOf(ChatEvent.Error("Open WebUI error: {\"code\":404}")), events.getOrThrow())
    }

    @Test fun generation_options_go_out_as_params_with_ollama_keys_for_ollama_models() = runTest {
        options = GenerationOptions(temperature = 0.3, topK = 12, maxTokens = 64)
        noTools()
        server.enqueue(jsonResp("""{"data":[{"id":"llama3","name":"Llama 3","owned_by":"ollama"}]}"""))
        server.enqueue(sse("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""))
        engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        server.takeRequest()
        assertEquals("/api/models", server.takeRequest().url.encodedPath)
        val body = server.takeRequest().body!!.utf8()
        assertTrue(body, body.contains("\"params\":{\"temperature\":0.3,\"max_tokens\":64,\"top_k\":12}"))
    }

    @Test fun default_generation_options_send_no_params_and_no_model_lookup() = runTest {
        noTools()
        server.enqueue(sse("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""))
        engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        server.takeRequest()
        val chat = server.takeRequest()
        assertEquals("/api/chat/completions", chat.url.encodedPath)
        assertFalse(chat.body!!.utf8().contains("\"params\""))
    }

    @Test fun turn_context_maxTokens_is_serialized_in_params() = runTest {
        noTools()
        server.enqueue(jsonResp("""{"data":[{"id":"llama3","name":"Llama 3","owned_by":"ollama"}]}"""))
        server.enqueue(sse("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""))
        engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList(), TurnContext(maxTokens = 192)).toList()
        server.takeRequest()
        assertEquals("/api/models", server.takeRequest().url.encodedPath)
        val body = server.takeRequest().body!!.utf8()
        assertTrue(body, body.contains("\"params\":{\"max_tokens\":192}"))
    }

    @Test fun turn_context_maxTokens_caps_higher_global_option_and_preserves_tighter_one() = runTest {
        options = GenerationOptions(maxTokens = 512)
        noTools()
        server.enqueue(jsonResp("""{"data":[{"id":"llama3","name":"Llama 3","owned_by":"ollama"}]}"""))
        server.enqueue(sse("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""))
        engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList(), TurnContext(maxTokens = 160)).toList()
        server.takeRequest()
        server.takeRequest()
        val cappedBody = server.takeRequest().body!!.utf8()
        assertTrue(cappedBody, cappedBody.contains("\"params\":{\"max_tokens\":160}"))

        options = GenerationOptions(maxTokens = 64)
        noTools()
        server.enqueue(jsonResp("""{"data":[{"id":"llama3","name":"Llama 3","owned_by":"ollama"}]}"""))
        server.enqueue(sse("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}"""))
        engine().stream(listOf(ChatMsg(Role.USER, "hi")), emptyList(), TurnContext(maxTokens = 160)).toList()
        server.takeRequest()
        server.takeRequest()
        val tighterBody = server.takeRequest().body!!.utf8()
        assertTrue(tighterBody, tighterBody.contains("\"params\":{\"max_tokens\":64}"))
    }
}
