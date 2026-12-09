package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The session -> OWUI chat link is persisted (PersistentOwuiChatStore). When that chat no longer
 * exists on the server (deleted in the OWUI web UI, server DB reset), Open WebUI's
 * POST /api/v1/chats/<id> answers 401 (ACCESS_PROHIBITED) or 404. The engine reports
 * "Open WebUI HTTP 401" but keeps the dead link, so every later turn of that session fails the
 * same way, across app restarts: server-side tools never work again for that chat.
 */
class OwuiStaleChatLinkTest {
    private lateinit var server: MockWebServer
    private val store = InMemoryOwuiChatStore()

    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.close() }

    private fun engine(failChatUpdate: Boolean = false) = OwuiEngine(
        configProvider = {
            OwuiConfig(
                baseUrl = server.url("/").toString().trimEnd('/').replace("http://", "https://"),
                cfClientId = "test-id", cfClientSecret = "test-secret", apiKey = "test-key", model = "rex",
            )
        },
        toolRunner = null,
        sessionIdProvider = { "s1" },
        chatStore = store,
        pollIntervalMs = 1,
        client = OwuiEngine.defaultClient().newBuilder()
            .addInterceptor { chain ->
                val req = chain.request()
                if (failChatUpdate && req.method == "POST" && req.url.encodedPath == "/api/v1/chats/live-chat") {
                    throw java.io.IOException("network down")
                }
                chain.proceed(req.newBuilder().url(req.url.newBuilder().scheme("http").build()).build())
            }.build(),
    )

    private fun jsonResp(code: Int, body: String) = MockResponse.Builder().code(code)
        .addHeader("Content-Type", "application/json").body(body).build()

    @Test fun deleted_server_chat_does_not_leave_the_session_permanently_broken() = runTest {
        store.put("s1", OwuiChatLink("deleted-chat", "old-asst"))
        val e = engine()
        server.enqueue(jsonResp(200, """{"id":"rex","meta":{"toolIds":["terminal"]}}"""))
        server.enqueue(jsonResp(401, """{"detail":"You do not have permission to access this resource."}"""))
        val first = e.stream(listOf(ChatMsg(Role.USER, "ls my drive")), emptyList()).toList()
        assertEquals(ChatEvent.Error("Open WebUI HTTP 401"), first.last())
        server.takeRequest() // tool ids lookup
        assertEquals("/api/v1/chats/deleted-chat", server.takeRequest().url.encodedPath)
        // After the server said the chat is gone, the session must not stay pinned to it.
        assertNotEquals(
            "dead chat link kept after the server rejected it",
            "deleted-chat",
            store.get("s1")?.chatId,
        )

        // The next turn of the same session starts a fresh chat and gets a normal answer.
        server.enqueue(jsonResp(200, """{"id":"rex","meta":{"toolIds":["terminal"]}}"""))
        server.enqueue(jsonResp(200, """{"id":"fresh-chat"}"""))
        server.enqueue(jsonResp(200, """{"status":true,"task_ids":["t1"],"chat_id":"fresh-chat"}"""))
        server.enqueue(jsonResp(200, """{"task_ids":[]}"""))
        val next = backgroundScope.async(Dispatchers.IO) { e.stream(listOf(ChatMsg(Role.USER, "again")), emptyList()).toList() }
        server.takeRequest() // tool ids lookup
        assertEquals("next turn did not start a fresh chat", "/api/v1/chats/new", server.takeRequest().url.encodedPath)
        val comp = server.takeRequest().body!!.utf8()
        assertTrue(comp, comp.contains("\"chat_id\":\"fresh-chat\""))
        val asstId = Regex("\"id\":\"([0-9a-f-]{36})\",\"user_message\"").find(comp)!!.groupValues[1]
        server.takeRequest() // task poll
        server.enqueue(jsonResp(200, """{"id":"fresh-chat","chat":{"history":{"messages":{"$asstId":{"content":"done"}}}}}"""))
        assertEquals(
            listOf(ChatEvent.Working("Open WebUI is running tools"), ChatEvent.Token("done"), ChatEvent.Done),
            next.await(),
        )
        assertEquals(OwuiChatLink("fresh-chat", asstId), store.get("s1"))
    }

    @Test fun server_error_keeps_the_chat_link() = runTest {
        store.put("s1", OwuiChatLink("live-chat", "old-asst"))
        server.enqueue(jsonResp(200, """{"id":"rex","meta":{"toolIds":["terminal"]}}"""))
        server.enqueue(jsonResp(500, """{"detail":"Internal Server Error"}"""))
        val events = engine().stream(listOf(ChatMsg(Role.USER, "ls my drive")), emptyList()).toList()
        assertEquals(ChatEvent.Error("Open WebUI HTTP 500"), events.last())
        assertEquals(OwuiChatLink("live-chat", "old-asst"), store.get("s1"))
    }

    @Test fun network_failure_keeps_the_chat_link() = runTest {
        store.put("s1", OwuiChatLink("live-chat", "old-asst"))
        server.enqueue(jsonResp(200, """{"id":"rex","meta":{"toolIds":["terminal"]}}"""))
        val events = engine(failChatUpdate = true).stream(listOf(ChatMsg(Role.USER, "ls my drive")), emptyList()).toList()
        assertEquals(ChatEvent.Error("Open WebUI: network down"), events.last())
        assertEquals(OwuiChatLink("live-chat", "old-asst"), store.get("s1"))
    }

    @Test fun cloudflare_access_rejection_keeps_the_chat_link() = runTest {
        store.put("s1", OwuiChatLink("live-chat", "old-asst"))
        server.enqueue(jsonResp(200, """{"id":"rex","meta":{"toolIds":["terminal"]}}"""))
        server.enqueue(
            MockResponse.Builder().code(401).addHeader("Content-Type", "text/html").body("<html>Access</html>").build(),
        )
        engine().stream(listOf(ChatMsg(Role.USER, "ls my drive")), emptyList()).toList()
        assertEquals(OwuiChatLink("live-chat", "old-asst"), store.get("s1"))
    }
}
