package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.gate.GateResult
import dev.lattice.edge.net.CfAccess
import dev.lattice.edge.tools.ToolExecutionContext
import dev.lattice.edge.tools.ToolRunner
import dev.lattice.edge.tools.toOpenAiTool
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** Everything needed to reach Open WebUI through Cloudflare Access. Never log instances. */
class OwuiConfig(
    val baseUrl: String,
    val cfClientId: String,
    val cfClientSecret: String,
    val apiKey: String,
    val model: String,
) {
    val complete: Boolean
        get() = baseUrl.startsWith("https://") &&
            CfAccess.validateCredentials(cfClientId, cfClientSecret) is GateResult.Pass &&
            apiKey.isNotBlank()

    /** Redacted on purpose so secrets never reach logs or crash reports. */
    override fun toString(): String = "OwuiConfig(baseUrl=$baseUrl, model=$model, secrets=<redacted>)"
}

/** [ownedBy] is Open WebUI's `owned_by` ("ollama", "openai", …), when the server reports it. */
data class OwuiModel(val id: String, val name: String, val ownedBy: String? = null)

data class ConnectionResult(
    val httpCode: Int?,
    val message: String,
    val ok: Boolean = httpCode in 200..299,
)

/**
 * Open WebUI OpenAI-compatible client: `GET {base}/api/models`, `POST {base}/api/chat/completions`
 * (stream=true, SSE). Every request carries the Cloudflare Access service-token headers and the
 * OWUI bearer key. Tool calls returned by the model are executed on-device through [toolRunner].
 */
class OwuiEngine(
    private val configProvider: suspend () -> OwuiConfig?,
    private val toolRunner: ToolRunner?,
    private val client: OkHttpClient = defaultClient(),
    private val healthTtlMs: Long = 30_000,
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * Send the phone's local tools as the OpenAI `tools` field. Default false.
     * Open WebUI docs (https://docs.openwebui.com/reference/server-side-tool-calling, checked 2026-11-30):
     * "If the request body contains a `tools` key, Open WebUI skips all server-side tool resolution",
     * so sending phone tools hides the model's own server tools (terminal, Drive, Lattice).
     * Server tools additionally need `tool_ids`, `chat_id` + message `id` and `session_id`; this engine
     * does not send those yet, so with the default the model simply answers without tools.
     */
    private val sendPhoneToolsToOwui: () -> Boolean = { false },
    /** App chat session id; one OWUI chat per session (server-side tools path). */
    private val sessionIdProvider: () -> String = { "default" },
    private val chatStore: OwuiChatStore = InMemoryOwuiChatStore(),
    private val pollIntervalMs: Long = 1_000,
    private val pollTimeoutMs: Long = 300_000,
    /** Sampling settings for the current chat (#52); sent as Open WebUI `params`. */
    private val optionsProvider: () -> GenerationOptions = { GenerationOptions() },
    /** Whole-call limit for the /api/models read in [isOllamaModel]; a timeout counts as a failed lookup. */
    private val ollamaLookupTimeoutMs: Long = OLLAMA_LOOKUP_TIMEOUT_MS,
    /**
     * Settings > Open WebUI > Paused. While true the engine makes no request of its own: [available] is
     * false without a health call, [listModels] is empty and [stream] ends with [PAUSED]. An explicit
     * [testConnection] still runs, so the user can check the server before turning the pause off.
     */
    private val paused: suspend () -> Boolean = { false },
    /**
     * Changes each time the pause is turned on or off. Every instance (chat, keyboard, dreaming) keeps
     * its own health cache, so each one drops it on a change instead of trusting an answer from before.
     */
    private val pauseGeneration: () -> Long = { 0L },
) : ChatEngine {

    override val id: EngineId = EngineId.OWUI

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

    @Volatile private var healthAt: Long = 0
    @Volatile private var healthOk: Boolean = false
    @Volatile private var seenPauseGeneration: Long = 0L
    /** model id -> owned_by, from the last /api/models read. */
    @Volatile private var ownedByCache: Map<String, String?> = emptyMap()
    /**
     * Time of the last failed /api/models lookup in [isOllamaModel], read from this engine's
     * [clock] (wall-clock time by default, so a clock set backwards ends the wait at once).
     * One window is shared by every model: a failure for one model also holds back lookups for
     * the others. Any successful [listModels] call clears it.
     */
    @Volatile private var lookupFailedAt: Long? = null

    /** [client] with a whole-call timeout, so a hanging /api/models stalls a chat for at most [ollamaLookupTimeoutMs]. */
    private val lookupClient: OkHttpClient by lazy {
        client.newBuilder().callTimeout(ollamaLookupTimeoutMs, TimeUnit.MILLISECONDS).build()
    }

    override suspend fun available(): Boolean {
        if (paused()) return false
        // The pause was turned on or off since the last check: a health answer from before it is stale.
        val gen = pauseGeneration()
        if (gen != seenPauseGeneration) { seenPauseGeneration = gen; healthAt = 0 }
        val cfg = configProvider() ?: return false
        if (!cfg.complete || cfg.model.isBlank()) return false
        val now = clock()
        if (healthAt != 0L && now - healthAt < healthTtlMs) return healthOk
        healthOk = testConnection(cfg).ok
        healthAt = now
        return healthOk
    }

    /** Forget the cached health result (e.g. after settings change). */
    fun invalidateHealth() { healthAt = 0 }

    suspend fun testConnection(cfg: OwuiConfig? = null): ConnectionResult = withContext(Dispatchers.IO) {
        val c = cfg ?: configProvider() ?: return@withContext ConnectionResult(null, "Not configured")
        if (!c.complete) return@withContext ConnectionResult(null, "Fill in https URL, CF id, CF secret and OWUI key")
        try {
            client.newCall(request(c, "/api/models").get().build()).execute().use { r ->
                if (isAccessRejection(r)) return@use ConnectionResult(r.code, ACCESS_REJECTED, ok = false)
                val hint = when (r.code) {
                    200 -> "OK"
                    401 -> "OWUI rejected the API key"
                    403 -> "Blocked by Cloudflare Access (check service token + Service Auth policy)"
                    else -> r.message.ifBlank { "HTTP ${r.code}" }
                }
                ConnectionResult(r.code, hint)
            }
        } catch (e: Exception) {
            ConnectionResult(null, e.javaClass.simpleName + (e.message?.let { ": $it" } ?: ""))
        }
    }

    suspend fun listModels(): List<OwuiModel> = fetchModels(client)

    private suspend fun fetchModels(http: OkHttpClient): List<OwuiModel> = withContext(Dispatchers.IO) {
        if (paused()) return@withContext emptyList()
        val cfg = configProvider()?.takeIf { it.complete } ?: return@withContext emptyList()
        http.newCall(request(cfg, "/api/models").get().build()).execute().use { r ->
            if (isAccessRejection(r)) error(ACCESS_REJECTED)
            if (!r.isSuccessful) error("OWUI /api/models HTTP ${r.code}")
            val root = json.parseToJsonElement(r.body.string())
            val arr = (root as? JsonObject)?.get("data") as? JsonArray ?: root as? JsonArray ?: JsonArray(emptyList())
            arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                OwuiModel(id, o["name"]?.jsonPrimitive?.contentOrNull ?: id, o["owned_by"]?.jsonPrimitive?.contentOrNull)
            }
        }.also { models ->
            ownedByCache = models.associate { it.id to it.ownedBy }
            lookupFailedAt = null
        }
    }

    /** True when Open WebUI serves [model] from Ollama; unknown counts as not Ollama (OpenAI-safe params). */
    private suspend fun isOllamaModel(model: String): Boolean {
        val failedAt = lookupFailedAt
        val waiting = failedAt != null && clock() - failedAt in 0 until OLLAMA_LOOKUP_RETRY_MS
        if (model !in ownedByCache && !waiting) {
            // Cache "not Ollama" only when the list loaded. After a failure (a timeout included),
            // skip the lookup for OLLAMA_LOOKUP_RETRY_MS so a hanging /api/models does not stall
            // every chat; each lookup is capped at ollamaLookupTimeoutMs.
            val result = runCatching { fetchModels(lookupClient) }
            result.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            if (result.isSuccess) {
                if (model !in ownedByCache) ownedByCache = ownedByCache + (model to null)
            } else {
                lookupFailedAt = clock()
            }
        }
        return ownedByCache[model] == "ollama"
    }

    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> =
        stream(history, tools, TurnContext())

    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> = flow {
        if (paused()) { emit(ChatEvent.Error(PAUSED)); return@flow }
        val cfg = configProvider()
        if (cfg == null || !cfg.complete || cfg.model.isBlank()) {
            emit(ChatEvent.Error("Open WebUI is not configured")); return@flow
        }
        // A memory block joins the system text after Chi's prompt, AGENTS.md and macro extras. The on-device
        // identity line is never sent: Open WebUI models keep their own system prompt.
        val messages = LocalPrompt.mergeSystem(history, "")
            .filter { it.role != Role.TOOL }.map { it.toWire() }.toMutableList()

        // Server-side tools path: only when phone tools are not sent and the model has attached tools.
        // Ephemeral (keyboard) requests never create an OWUI chat record.
        if (!sendPhoneToolsToOwui() && currentCoroutineContext()[OwuiEphemeralKey] == null) {
            val st = OwuiServerTools(client, { path -> request(cfg, path) }, chatStore, pollIntervalMs, pollTimeoutMs)
            try {
                // Older OWUI or no such endpoint: fall back to plain streaming. Access rejection still fails.
                val ids = try { st.toolIds(cfg.model) } catch (e: OwuiServerTools.HttpError) {
                    if (e.accessRejected) throw e else emptyList()
                } catch (e: kotlinx.serialization.SerializationException) { emptyList() }
                if (ids.isNotEmpty()) {
                    val userText = history.lastOrNull { it.role == Role.USER }?.content.orEmpty()
                    // Early signal so the Router's first-output watch doesn't fall back mid-task.
                    emit(ChatEvent.Working("Open WebUI is running tools"))
                    when (val res = st.turnResult(sessionIdProvider(), cfg.model, messages, userText, ids)) {
                        is OwuiTurnResult.Completed -> emit(ChatEvent.Token(res.content))
                        is OwuiTurnResult.PendingQueued -> emit(
                            ChatEvent.Working("Open WebUI task queued (chat=${res.chatId}, tasks=${res.pendingTaskIds.size}); awaiting completion"),
                        )
                    }
                    emit(ChatEvent.Done); return@flow
                }
            } catch (e: OwuiServerTools.HttpError) {
                emit(ChatEvent.Error(if (e.accessRejected) ACCESS_REJECTED else "Open WebUI HTTP ${e.code}")); return@flow
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                emit(ChatEvent.Error("Open WebUI: ${e.message ?: e.javaClass.simpleName}")); return@flow
            }
        }
        val toolJson = tools.takeIf { it.isNotEmpty() && toolRunner != null && sendPhoneToolsToOwui() }?.map { it.toOpenAiTool() }
        val options = optionsProvider().cappedAt(turn.maxTokens)
        val params = if (options.isDefault) null else options.owuiParams(ollama = isOllamaModel(cfg.model))

        repeat(MAX_TOOL_ROUNDS + 1) { round ->
            val body = json.encodeToString(WireRequest.serializer(), WireRequest(cfg.model, messages, true, toolJson, params))
            val call = client.newCall(
                request(cfg, "/api/chat/completions")
                    .header("Accept", "text/event-stream")
                    .post(body.toRequestBody(JSON_TYPE))
                    .build(),
            )
            val calls = sortedMapOf<Int, ToolCallAcc>()
            var gotText = false
            // Content that is only whitespace (e.g. "\n\n" left after a think block) is no answer
            // either: track it apart from gotText so tokens still stream as they arrive.
            var gotNonBlank = false
            // Cancel the HTTP call as soon as this flow starts cancelling (for example when the
            // router's first-output wait runs out). A plain invokeOnCompletion fires only after
            // the job finishes, which never happens while this thread is blocked in the read.
            // The watcher is a child of this flow's job; on normal completion it is cancelled
            // below, and its call.cancel() on a finished call does nothing.
            val watcher = CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                call.execute().use { r ->
                    if (isAccessRejection(r)) {
                        emit(ChatEvent.Error(ACCESS_REJECTED)); return@flow
                    }
                    if (!r.isSuccessful) {
                        emit(ChatEvent.Error("Open WebUI HTTP ${r.code}")); return@flow
                    }
                    val ctype = r.header("Content-Type").orEmpty()
                    if (ctype.startsWith("application/json")) {
                        // Server ignored stream=true: treat as one complete response.
                        var fullThinking: String? = null
                        var fullToken: String? = null
                        val err = parseChunk(
                            r.body.string(),
                            calls,
                            isFull = true,
                            onToken = { fullToken = it },
                            onThinking = { fullThinking = it },
                        )
                        if (err != null) { emit(ChatEvent.Error(err)); return@flow }
                        fullThinking?.let { emit(ChatEvent.Thinking(it)) }
                        fullToken?.let {
                            gotText = true
                            if (it.isNotBlank()) gotNonBlank = true
                            emit(ChatEvent.Token(it))
                        }
                    } else {
                        val source = r.body.source()
                        while (true) {
                            val line = source.readUtf8Line() ?: break
                            if (!line.startsWith("data:")) continue
                            val data = line.removePrefix("data:").trim()
                            if (data.isEmpty()) continue
                            if (data == "[DONE]") break
                            var thinking: String? = null
                            var token: String? = null
                            val err = parseChunk(
                                data,
                                calls,
                                isFull = false,
                                onToken = { token = it },
                                onThinking = { thinking = it },
                            )
                            if (err != null) { emit(ChatEvent.Error(err)); return@flow }
                            thinking?.let { emit(ChatEvent.Thinking(it)) }
                            token?.let {
                                gotText = true
                                if (it.isNotBlank()) gotNonBlank = true
                                emit(ChatEvent.Token(it))
                            }
                        }
                    }
                }
            } catch (e: java.io.IOException) {
                // A call the watcher cancelled fails with an IOException; report it as the
                // cancellation it is, not as an engine failure.
                currentCoroutineContext().ensureActive()
                throw e
            } finally {
                watcher.cancel()
            }

            // Run tool calls only when this request offered phone tools. A server that streams
            // tool_calls anyway (a pipe, filter or proxy) never gets them run: its text so far is
            // the reply, and with no text it is an error, so the router can fall back.
            if (calls.isNotEmpty() && toolJson == null) {
                if (gotText) emit(ChatEvent.Done)
                else emit(ChatEvent.Error("Server asked to run ${calls.values.joinToString { it.name.ifBlank { "a tool" } }}, but no phone tools were offered"))
                return@flow
            }
            if (calls.isEmpty() || toolRunner == null) {
                // No content, or only whitespace (only reasoning, only [DONE], or a filter blanked
                // it), is no answer: fail so the router can fall back, as the server-tools path
                // does with content.isBlank(). Only before any phone tool ran, so a fallback never
                // re-runs a tool that already acted.
                if (!gotNonBlank && round == 0) emit(ChatEvent.Error("Open WebUI reply was empty"))
                else emit(ChatEvent.Done)
                return@flow
            }
            // Last allowed request: no request is left to send these tools' results, so don't run them.
            if (round == MAX_TOOL_ROUNDS) return@repeat
            val wireCalls = calls.values.mapIndexed { i, c ->
                WireToolCall(c.id.ifBlank { "call_$i" }, function = WireFunction(c.name, c.args.toString().ifBlank { "{}" }))
            }
            messages += WireMessage(role = "assistant", content = null, toolCalls = wireCalls)
            for (c in wireCalls) {
                emit(ChatEvent.ToolCall(c.id, c.function.name, c.function.arguments))
                val result = toolRunner.runWithContext(
                    c.function.name,
                    c.function.arguments,
                    ToolExecutionContext(
                        sessionId = sessionIdProvider(),
                        idempotencyKey = c.id.takeIf { it.isNotBlank() },
                    ),
                )
                emit(ChatEvent.ToolResult(c.id, c.function.name, result))
                messages += WireMessage(role = "tool", content = result, toolCallId = c.id, name = c.function.name)
            }
        }
        emit(ChatEvent.Error("Stopped after $MAX_TOOL_ROUNDS tool rounds"))
    }.flowOn(Dispatchers.IO)

    /** Returns an error string, or null. Streams content and reasoning deltas to [onToken] / [onThinking]. */
    private fun parseChunk(
        data: String,
        calls: MutableMap<Int, ToolCallAcc>,
        isFull: Boolean,
        onToken: (String) -> Unit = {},
        onThinking: (String) -> Unit = {},
    ): String? {
        val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return null
        obj["error"]?.takeIf { it !is JsonNull }?.let { e ->
            // Some proxies put an object in message; read it with safe casts so nothing throws out of the flow.
            val msg = when (val m = (e as? JsonObject)?.get("message")) {
                is JsonObject -> (m["message"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: (m["detail"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: m.toString()
                is JsonPrimitive -> m.contentOrNull ?: e.toString()
                else -> e.toString()
            }
            return "Open WebUI error: $msg"
        }
        val choice = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        val part = choice[if (isFull) "message" else "delta"] as? JsonObject ?: return null
        val thought = part["reasoning_content"]?.jsonPrimitive?.contentOrNull
            ?: part["reasoning"]?.jsonPrimitive?.contentOrNull
            ?: part["thinking"]?.jsonPrimitive?.contentOrNull
        thought?.takeIf { it.isNotEmpty() }?.let(onThinking)
        part["content"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }?.let(onToken)
        (part["tool_calls"] as? JsonArray)?.forEachIndexed { pos, el ->
            val tc = el.jsonObject
            val idx = tc["index"]?.jsonPrimitive?.intOrNull ?: pos
            val acc = calls.getOrPut(idx) { ToolCallAcc() }
            tc["id"]?.jsonPrimitive?.contentOrNull?.let { acc.id = it }
            (tc["function"] as? JsonObject)?.let { f ->
                f["name"]?.jsonPrimitive?.contentOrNull?.let { acc.name = it }
                f["arguments"]?.jsonPrimitive?.contentOrNull?.let { acc.args.append(it) }
            }
        }
        return null
    }

    private fun request(cfg: OwuiConfig, path: String): Request.Builder =
        CfAccess.applyHeaders(Request.Builder().url(cfg.baseUrl.trimEnd('/') + path), cfg.cfClientId, cfg.cfClientSecret)
            .header("Authorization", "Bearer ${cfg.apiKey}")

    /** See [CfAccess.isAccessRejection]. */
    private fun isAccessRejection(r: okhttp3.Response): Boolean = CfAccess.isAccessRejection(r)

    private class ToolCallAcc(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder())

    companion object {
        const val HEADER_CF_ID = CfAccess.HEADER_CF_ID
        const val HEADER_CF_SECRET = CfAccess.HEADER_CF_SECRET
        const val MAX_TOOL_ROUNDS = 4
        /** How long a failed Ollama model lookup is trusted before /api/models is read again. */
        const val OLLAMA_LOOKUP_RETRY_MS = 60_000L
        /** How long an Ollama model lookup may take before it is cancelled and counted as failed. */
        const val OLLAMA_LOOKUP_TIMEOUT_MS = 10_000L
        const val ACCESS_REJECTED = "Access rejected: check service token"
        const val PAUSED = "Open WebUI is paused (Settings > Models > Open WebUI)"
        private val JSON_TYPE = "application/json".toMediaType()

        /** 10 s connect, 120 s read, redirects not followed (see [CfAccess.noRedirectClientBuilder]). */
        fun defaultClient(): OkHttpClient = CfAccess.noRedirectClientBuilder(
            connectTimeoutMs = 10_000,
            readTimeoutMs = 120_000,
        ).build()
    }
}

private fun ChatMsg.toWire() = WireMessage(
    role = when (role) {
        Role.SYSTEM -> "system"; Role.USER -> "user"; Role.ASSISTANT -> "assistant"; Role.TOOL -> "tool"
    },
    content = content,
)

@Serializable
internal data class WireRequest(
    val model: String,
    val messages: List<WireMessage>,
    val stream: Boolean = true,
    val tools: List<JsonObject>? = null,
    /** Open WebUI model params (temperature, top_p, …), mapped per backend by the server. */
    val params: JsonObject? = null,
)

@Serializable
internal data class WireMessage(
    val role: String,
    val content: String? = null,
    @SerialName("tool_calls") val toolCalls: List<WireToolCall>? = null,
    @SerialName("tool_call_id") val toolCallId: String? = null,
    val name: String? = null,
)

@Serializable
internal data class WireToolCall(val id: String, val type: String = "function", val function: WireFunction)

@Serializable
internal data class WireFunction(val name: String, val arguments: String)
