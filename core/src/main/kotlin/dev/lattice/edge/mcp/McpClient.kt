package dev.lattice.edge.mcp

import dev.lattice.edge.net.CfAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Generic MCP client: MCP Streamable HTTP (JSON-RPC 2.0 over POST).
 *
 * [connect] runs `initialize`, sends `notifications/initialized`, then follows `tools/list` cursors.
 * The `Mcp-Session-Id` response header is kept and sent on every later call. [callTool] runs
 * `tools/call` and returns the text content joined, capped at [MAX_RESULT_CHARS].
 *
 * Responses may be `application/json` or `text/event-stream`; for SSE the first `data:` JSON-RPC
 * result is used. URLs must be https, with no userinfo. Plain http for loopback hosts exists only
 * for tests ([allowLoopbackHttp]). Tokens are never logged.
 */
class McpClient internal constructor(
    private val allowLoopbackHttp: Boolean,
    client: OkHttpClient = defaultClient(),
    private val json: Json = defaultJson(),
) {
    constructor(client: OkHttpClient = defaultClient(), json: Json = defaultJson()) : this(false, client, json)

    private val client: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val ids = AtomicInteger()

    private sealed interface Rpc {
        data class Ok(val result: JsonElement?, val sessionId: String?) : Rpc
        data class Failed(val status: McpStatus, val message: String, val namedVersion: String? = null) : Rpc
    }

    /** Runs `initialize` + `notifications/initialized` + `tools/list` (all cursor pages). */
    suspend fun connect(config: McpServerConfig, secret: suspend (String) -> String): McpConnectResult =
        withContext(Dispatchers.IO) {
            val url = allowedUrl(config.url)
                ?: return@withContext McpConnectResult.Failed(McpStatus.UNREACHABLE, "Invalid or unsupported URL")
            val headers = runCatching { headersFor(config.auth, secret) }.getOrElse { error ->
                if (error is CancellationException) throw error
                return@withContext McpConnectResult.Failed(McpStatus.AUTH_REJECTED, "Sign-in secret unavailable")
            } ?: return@withContext McpConnectResult.Failed(McpStatus.AUTH_REJECTED, "Sign-in secret is missing")

            var version = PROTOCOL_VERSION
            var init = rpc(url, headers, sessionId = null, method = "initialize", params = initParams(version), expectResponse = true)
            // F-MCP-2: one retry with the protocol version the server's error names.
            if (init is Rpc.Failed && init.status == McpStatus.UNSUPPORTED && !init.namedVersion.isNullOrBlank() && init.namedVersion != version) {
                version = init.namedVersion
                init = rpc(url, headers, sessionId = null, method = "initialize", params = initParams(version), expectResponse = true)
            }
            val initOk = init as? Rpc.Ok
                ?: return@withContext failed(init as Rpc.Failed, (init as Rpc.Failed).status)
            val sessionId = initOk.sessionId

            val note = rpc(url, headers, sessionId, "notifications/initialized", null, expectResponse = false)
            if (note is Rpc.Failed) {
                return@withContext McpConnectResult.Failed(note.status, note.message)
            }

            val tools = ArrayList<McpTool>()
            var cursor: String? = null
            var page = 0
            while (page++ < MAX_LIST_PAGES) {
                val params = buildJsonObject { cursor?.let { put("cursor", it) } }
                val listed = rpc(url, headers, sessionId, "tools/list", params, expectResponse = true)
                val listOk = listed as? Rpc.Ok
                    ?: return@withContext failed(
                        listed as Rpc.Failed,
                        if ((listed as Rpc.Failed).status == McpStatus.AUTH_REJECTED) McpStatus.AUTH_REJECTED else McpStatus.UNREACHABLE,
                    )
                val result = listOk.result as? JsonObject
                    ?: return@withContext McpConnectResult.Failed(McpStatus.UNSUPPORTED, "tools/list result is not an object")
                val arr = result["tools"] as? JsonArray ?: JsonArray(emptyList())
                for (element in arr) {
                    val tool = element as? JsonObject ?: continue
                    if (tools.size >= MAX_TOOLS) break
                    parseTool(tool)?.let { tools += it }
                }
                val next = (result["nextCursor"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
                if (next.isNullOrBlank() || next == cursor) break
                cursor = next
            }
            McpConnectResult.Connected(sessionId, tools)
        }

    /** Runs one `tools/call`. Returns the joined text content, capped at [MAX_RESULT_CHARS]. */
    suspend fun callTool(
        config: McpServerConfig,
        sessionId: String?,
        toolName: String,
        argumentsJson: String,
        secret: suspend (String) -> String,
    ): McpToolCallResult = withContext(Dispatchers.IO) {
        val url = allowedUrl(config.url)
            ?: return@withContext McpToolCallResult.Failure(McpStatus.UNREACHABLE, "Invalid or unsupported URL")
        val headers = runCatching { headersFor(config.auth, secret) }.getOrElse { error ->
            if (error is CancellationException) throw error
            return@withContext McpToolCallResult.Failure(McpStatus.AUTH_REJECTED, "Sign-in secret unavailable")
        } ?: return@withContext McpToolCallResult.Failure(McpStatus.AUTH_REJECTED, "Sign-in secret is missing")
        val arguments = runCatching { json.parseToJsonElement(argumentsJson.ifBlank { "{}" }) as? JsonObject }.getOrNull()
            ?: return@withContext McpToolCallResult.Failure(McpStatus.UNREACHABLE, "Arguments must be a JSON object")
        val params = buildJsonObject {
            put("name", toolName)
            put("arguments", arguments)
        }
        val response = rpc(url, headers, sessionId, "tools/call", params, expectResponse = true)
        when (response) {
            is Rpc.Failed -> McpToolCallResult.Failure(response.status, response.message)
            is Rpc.Ok -> {
                val result = response.result as? JsonObject
                    ?: return@withContext McpToolCallResult.Failure(McpStatus.UNSUPPORTED, "Tool result is not an object")
                val parts = (result["content"] as? JsonArray).orEmpty().mapNotNull { element ->
                    val item = element as? JsonObject ?: return@mapNotNull null
                    if ((item["type"] as? JsonPrimitive)?.contentOrNull != "text") return@mapNotNull null
                    (item["text"] as? JsonPrimitive)?.contentOrNull
                }
                var text = parts.joinToString("\n")
                if (text.length > MAX_RESULT_CHARS) text = text.take(MAX_RESULT_CHARS) + TRUNCATED_SUFFIX
                McpToolCallResult.Success(text)
            }
        }
    }

    private suspend fun rpc(
        url: HttpUrl,
        headers: Map<String, String>,
        sessionId: String?,
        method: String,
        params: JsonObject?,
        expectResponse: Boolean,
    ): Rpc {
        val id = if (expectResponse) ids.incrementAndGet().toLong() else null
        val bodyObj = buildJsonObject {
            put("jsonrpc", "2.0")
            if (id != null) put("id", id)
            put("method", method)
            if (params != null) put("params", params)
        }
        val builder = Request.Builder()
            .url(url)
            .post(bodyObj.toString().toRequestBody(JSON_MEDIA))
            .header("Accept", "application/json, text/event-stream")
        headers.forEach { (key, value) -> builder.header(key, value) }
        if (!sessionId.isNullOrBlank()) builder.header(SESSION_HEADER, sessionId)
        try {
            client.newCall(builder.build()).execute().use { response ->
                val returnedSession = response.header(SESSION_HEADER)?.takeIf { it.isNotBlank() }
                if (response.code == 401 || response.code == 403 || CfAccess.isAccessRejection(response)) {
                    return Rpc.Failed(McpStatus.AUTH_REJECTED, "Sign-in rejected (HTTP ${response.code})")
                }
                if (!response.isSuccessful) return Rpc.Failed(McpStatus.UNREACHABLE, "Server returned HTTP ${response.code}")
                if (!expectResponse) return Rpc.Ok(null, returnedSession)
                val contentType = response.header("Content-Type").orEmpty().lowercase()
                val source = response.body.source()
                if (!source.request(MAX_BODY_BYTES + 1) || source.buffer.size <= MAX_BODY_BYTES) Unit
                else return Rpc.Failed(McpStatus.UNSUPPORTED, "Response larger than ${MAX_BODY_BYTES / 1024} KB")
                val raw = source.buffer.readUtf8()
                val payload = if (contentType.startsWith("text/event-stream")) firstSseData(raw) else raw
                if (payload.isBlank()) return Rpc.Failed(McpStatus.UNSUPPORTED, "Empty response")
                val obj = runCatching { json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
                    ?: return Rpc.Failed(McpStatus.UNSUPPORTED, "Response is not JSON-RPC")
                val error = obj["error"] as? JsonObject
                if (error != null) {
                    val message = (error["message"] as? JsonPrimitive)?.contentOrNull ?: error.toString()
                    val named = VERSION_RE.find(message)?.value
                    val status = if (method == "initialize") McpStatus.UNSUPPORTED else McpStatus.UNREACHABLE
                    return Rpc.Failed(status, message, named)
                }
                val result = obj["result"]
                if (result == null || result is JsonNull) return Rpc.Failed(McpStatus.UNSUPPORTED, "Missing JSON-RPC result")
                return Rpc.Ok(result, returnedSession)
            }
        } catch (e: IOException) {
            return Rpc.Failed(McpStatus.UNREACHABLE, e.message ?: "Can't reach server")
        }
    }

    private fun failed(failure: Rpc.Failed, status: McpStatus): McpConnectResult.Failed =
        McpConnectResult.Failed(status, failure.message)

    private fun initParams(version: String): JsonObject = buildJsonObject {
        put("protocolVersion", version)
        putJsonObject("capabilities") {}
        putJsonObject("clientInfo") {
            put("name", CLIENT_NAME)
            put("version", CLIENT_VERSION)
        }
    }

    private fun parseTool(obj: JsonObject): McpTool? {
        val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val rawDescription = (obj["description"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val description = McpNaming.descriptionTrimmed(rawDescription, name)
        val annotations = obj["annotations"] as? JsonObject
        val hint = (annotations?.get("readOnlyHint") as? JsonPrimitive)?.booleanOrNull
        val readOnly = hint == true
        val schema = obj["inputSchema"] as? JsonObject
        return McpTool(
            name = name,
            description = description,
            example = McpNaming.exampleFromSchema(schema),
            isRead = readOnly,
            inputSchema = schema,
            labeled = hint != null,
        )
    }

    private suspend fun headersFor(auth: McpAuth, secret: suspend (String) -> String): Map<String, String>? = when (auth) {
        McpAuth.None -> emptyMap()
        is McpAuth.Bearer -> {
            val token = secret(auth.secretKey).trim()
            if (token.isEmpty()) null else mapOf("Authorization" to "Bearer $token")
        }
        is McpAuth.CfAccess -> {
            val id = secret(auth.idKey).trim()
            val value = secret(auth.secretKey).trim()
            if (id.isEmpty() || value.isEmpty()) null
            else mapOf(CfAccess.HEADER_CF_ID to id, CfAccess.HEADER_CF_SECRET to value)
        }
    }

    private fun allowedUrl(raw: String): HttpUrl? {
        val url = raw.trim().toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        if (url.isHttps) return url
        if (allowLoopbackHttp && url.host.lowercase().trim('[', ']') in LOOPBACK_HOSTS) return url
        return null
    }

    private fun firstSseData(raw: String): String {
        val data = StringBuilder()
        var started = false
        for (line in raw.lineSequence()) {
            when {
                line.isEmpty() -> if (started) break
                line.startsWith("data:") -> {
                    started = true
                    if (data.isNotEmpty()) data.append("\n")
                    data.append(line.removePrefix("data:").trimStart())
                }
            }
        }
        return data.toString().trim()
    }

    companion object {
        const val PROTOCOL_VERSION = "2025-06-18"
        const val SESSION_HEADER = "Mcp-Session-Id"
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val CALL_TIMEOUT_MS = 30_000L
        const val MAX_RESULT_CHARS = 16 * 1024
        /** A reply is read at most this far into memory; a larger one is refused, not truncated. */
        const val MAX_BODY_BYTES = 2L * 1024 * 1024
        /** At most this many tools are kept from one server. */
        const val MAX_TOOLS = 256
        const val TRUNCATED_SUFFIX = "…[truncated]"
        const val CLIENT_NAME = "lattice-edge"
        const val CLIENT_VERSION = "1.0.3"
        private const val MAX_LIST_PAGES = 50
        private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "::1")
        private val VERSION_RE = Regex("\\d{4}-\\d{2}-\\d{2}")
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        private fun defaultJson(): Json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

        /** Connect timeout 10 s, call timeout 30 s; redirects are refused. */
        fun defaultClient(): OkHttpClient = CfAccess.noRedirectClientBuilder(
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            readTimeoutMs = CALL_TIMEOUT_MS,
        )
            .writeTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }
}
