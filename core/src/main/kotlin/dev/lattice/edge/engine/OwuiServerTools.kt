package dev.lattice.edge.engine

import dev.lattice.edge.net.CfAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

/** One app chat session's link to its Open WebUI chat. */
data class OwuiChatLink(val chatId: String, val lastAssistantId: String?)

/** Pure persistence seam: app session id -> OWUI chat. The app may back this with Room/DataStore. */
interface OwuiChatStore {
    suspend fun get(sessionId: String): OwuiChatLink?
    suspend fun put(sessionId: String, link: OwuiChatLink)
    suspend fun delete(sessionId: String) {}
    suspend fun clear() {}
}

class InMemoryOwuiChatStore : OwuiChatStore {
    private val map = java.util.concurrent.ConcurrentHashMap<String, OwuiChatLink>()
    override suspend fun get(sessionId: String) = map[sessionId]
    override suspend fun put(sessionId: String, link: OwuiChatLink) { map[sessionId] = link }
    override suspend fun delete(sessionId: String) { map.remove(sessionId) }
    override suspend fun clear() { map.clear() }
}

sealed interface OwuiTurnResult {
    data class Completed(val content: String) : OwuiTurnResult
    data class PendingQueued(
        val chatId: String,
        val assistantId: String,
        val pendingTaskIds: List<String>,
    ) : OwuiTurnResult
}

/**
 * Server-side tool calling over the API ("Path A"), per
 * https://docs.openwebui.com/reference/server-side-tool-calling (checked 2026-11-30):
 *  - tool ids: GET /api/v1/models/model?id=<model> -> `meta.toolIds` (doc says the web UI copies
 *    meta.toolIds into tool_ids; response envelope not shown in the doc: UNVERIFIED).
 *  - first turn: POST /api/v1/chats/new {chat:{title,models,history:{currentId,messages}}} -> `.id`.
 *  - later turns: POST /api/v1/chats/<id> {chat:{history:{currentId,messages}}}, merged per message
 *    (https://docs.openwebui.com/reference/api-flow).
 *  - completion: POST /api/chat/completions with stream, chat_id, id (assistant msg id), user_message,
 *    session_id, tool_ids and NO `tools` key ("If the request body contains a `tools` key, Open WebUI
 *    skips all server-side tool resolution"). With session_id the reply is a JSON ack and runs server-side.
 *  - result: poll GET /api/tasks/chat/<chat_id> until `task_ids` is empty, then
 *    GET /api/v1/chats/<chat_id> -> chat.history.messages[<assistant id>].content.
 */
internal class OwuiServerTools(
    private val client: OkHttpClient,
    private val request: (String) -> Request.Builder,
    private val store: OwuiChatStore,
    private val pollMs: Long,
    private val timeoutMs: Long,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true }

    class HttpError(val code: Int, val accessRejected: Boolean) : Exception("HTTP $code")

    /**
     * Cancels the HTTP call as soon as the caller starts cancelling (router wait ran out, or Stop),
     * as OwuiEngine does for the stream; a blocked read otherwise holds on until the read timeout.
     */
    private suspend fun send(b: Request.Builder): JsonElement? {
        val call = client.newCall(b.build())
        val watcher = CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            call.execute().use { r ->
                if (CfAccess.isAccessRejection(r)) throw HttpError(r.code, true)
                if (!r.isSuccessful) throw HttpError(r.code, false)
                val s = r.body.string()
                return if (s.isBlank()) null else json.parseToJsonElement(s)
            }
        } catch (e: java.io.IOException) {
            // A call the watcher cancelled fails with an IOException: report it as cancellation.
            currentCoroutineContext().ensureActive()
            throw e
        } finally {
            watcher.cancel()
        }
    }

    private suspend fun post(path: String, body: JsonObject) = send(request(path).post(body.toString().toRequestBody(JSON)))
    private suspend fun get(path: String) = send(request(path).get())

    suspend fun toolIds(model: String): List<String> {
        val root = get("/api/v1/models/model?id=" + java.net.URLEncoder.encode(model, "UTF-8")) as? JsonObject ?: return emptyList()
        val meta = (root["meta"] ?: (root["info"] as? JsonObject)?.get("meta")) as? JsonObject ?: return emptyList()
        return (meta["toolIds"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
    }

    /** Runs one turn; returns the assistant text or throws if still queued past [timeoutMs]. */
    suspend fun turn(sessionId: String, model: String, messages: List<WireMessage>, userText: String, toolIds: List<String>): String =
        when (val res = turnResult(sessionId, model, messages, userText, toolIds)) {
            is OwuiTurnResult.Completed -> res.content
            is OwuiTurnResult.PendingQueued -> error("Open WebUI task queued (${res.chatId}): awaiting completion")
        }

    /** Runs one turn, returning [OwuiTurnResult.PendingQueued] cleanly when [timeoutMs] elapses before tasks finish. */
    suspend fun turnResult(sessionId: String, model: String, messages: List<WireMessage>, userText: String, toolIds: List<String>): OwuiTurnResult {
        val userId = newId(); val asstId = newId(); val ts = now() / 1000
        val link = store.get(sessionId)
        val userMsg = buildJsonObject {
            put("id", userId); put("role", "user"); put("content", userText); put("timestamp", ts)
            put("parentId", link?.lastAssistantId?.let { JsonPrimitive(it) } ?: JsonNull)
            putJsonArray("childrenIds") { add(JsonPrimitive(asstId)) }
            putJsonArray("models") { add(JsonPrimitive(model)) }
        }
        val asstMsg = buildJsonObject {
            put("id", asstId); put("role", "assistant"); put("content", ""); put("parentId", userId)
            putJsonArray("childrenIds") {}; put("model", model); put("modelName", model); put("modelIdx", 0)
            put("done", false); put("timestamp", ts)
        }
        val history = buildJsonObject {
            put("currentId", asstId)
            putJsonObject("messages") { put(userId, userMsg); put(asstId, asstMsg) }
        }
        val chatId = if (link == null) {
            val res = post("/api/v1/chats/new", buildJsonObject {
                putJsonObject("chat") {
                    put("title", userText.take(60)); putJsonArray("models") { add(JsonPrimitive(model)) }; put("history", history)
                }
            }) as? JsonObject
            res?.get("id")?.jsonPrimitive?.contentOrNull ?: error("OWUI did not return a chat id")
        } else {
            try {
                post("/api/v1/chats/${link.chatId}", buildJsonObject { putJsonObject("chat") { put("history", history) } })
            } catch (e: HttpError) {
                // Open WebUI answers 401 (ACCESS_PROHIBITED) or 404 for a chat it no longer has. This turn
                // still fails, but the dead link goes so the next turn starts a new chat.
                if (!e.accessRejected && (e.code == 401 || e.code == 404)) store.delete(sessionId)
                throw e
            }
            link.chatId
        }
        store.put(sessionId, OwuiChatLink(chatId, link?.lastAssistantId))

        post("/api/chat/completions", buildJsonObject {
            put("model", model)
            put("messages", buildJsonArray {
                messages.forEach { m -> add(buildJsonObject { put("role", m.role); put("content", m.content) }) }
            })
            put("stream", true)
            put("chat_id", chatId)
            put("id", asstId)
            put("user_message", userMsg)
            put("session_id", "lattice-edge-$sessionId")
            putJsonArray("tool_ids") { toolIds.forEach { add(JsonPrimitive(it)) } }
        })

        val deadline = now() + timeoutMs
        while (true) {
            val tasks = (get("/api/tasks/chat/$chatId") as? JsonObject)?.get("task_ids") as? JsonArray
            if (tasks == null || tasks.isEmpty()) break
            if (now() > deadline) {
                val pendingIds = tasks.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                return OwuiTurnResult.PendingQueued(chatId, asstId, pendingIds)
            }
            delay(pollMs)
        }
        val chat = get("/api/v1/chats/$chatId") as? JsonObject
        val content = chat?.get("chat")?.jsonObject?.get("history")?.jsonObject?.get("messages")?.jsonObject
            ?.get(asstId)?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
            ?: error("Open WebUI reply not found in chat")
        // Tasks done but nothing saved: no answer, so fail (the router can fall back) and keep the old parent.
        if (content.isBlank()) error("Open WebUI reply was empty")
        store.put(sessionId, OwuiChatLink(chatId, asstId))
        return OwuiTurnResult.Completed(content)
    }

    companion object { private val JSON = "application/json".toMediaType() }
}
