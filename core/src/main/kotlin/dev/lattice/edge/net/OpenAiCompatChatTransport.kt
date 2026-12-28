package dev.lattice.edge.net

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import dev.lattice.edge.screen.AuditReceipt
import dev.lattice.edge.screen.ConfirmationBroker
import dev.lattice.edge.screen.McpConnectorTarget
import dev.lattice.edge.screen.ScreenContextPayload
import dev.lattice.edge.screen.UserConfirmationPrompt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/**
 * Pure-JVM seam for resolving an API key by opaque handle from `SecretStore.getNamed(handle)`
 * (in `app/src/main/kotlin/dev/lattice/edge/data/SecretStore.kt`). Raw secrets must never appear
 * in prompts, logs, error messages, or `toString()`.
 */
fun interface SecretHandleResolver {
    suspend fun resolve(handle: String): String?
}

/**
 * Endpoint and safety configuration for [OpenAiCompatChatTransport].
 *
 * [secretHandle] is an opaque lookup key passed to [SecretHandleResolver], never a raw API key.
 * [allowLocalLoopback] defaults to `false`; when `true`, plain `http://` is permitted only when
 * the resolved address is loopback (`127.0.0.1`, `localhost`, or `::1`).
 */
data class OpenAiCompatEndpointConfig(
    val baseUrl: String,
    val model: String,
    val secretHandle: String? = null,
    val requireAuth: Boolean = secretHandle != null,
    val allowLocalLoopback: Boolean = false,
    val connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    val readTimeoutMs: Long = DEFAULT_READ_TIMEOUT_MS,
    val callTimeoutMs: Long = DEFAULT_CALL_TIMEOUT_MS,
    val maxResponseBytes: Long = DEFAULT_MAX_RESPONSE_BYTES,
) {
    override fun toString(): String =
        "OpenAiCompatEndpointConfig(baseUrl=$baseUrl, model=$model, " +
            "secretHandlePresent=${!secretHandle.isNullOrBlank()}, requireAuth=$requireAuth, " +
            "allowLocalLoopback=$allowLocalLoopback, connectTimeoutMs=$connectTimeoutMs, " +
            "readTimeoutMs=$readTimeoutMs, callTimeoutMs=$callTimeoutMs, " +
            "maxResponseBytes=$maxResponseBytes)"

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000L
        const val DEFAULT_READ_TIMEOUT_MS = 30_000L
        const val DEFAULT_CALL_TIMEOUT_MS = 60_000L
        const val DEFAULT_MAX_RESPONSE_BYTES = 1L * 1024 * 1024
    }
}

/**
 * Outbound authorization configuration wired against [ConfirmationBroker].
 * Every outbound chat completions request must pass [broker].authorize before the HTTP call runs.
 */
data class OutboundChatConfirmationPolicy(
    val connector: McpConnectorTarget = McpConnectorTarget.VERCEL_MCP,
    val sourcePackage: String = "dev.lattice.edge.net",
    val privateMode: Boolean = false,
    val neverAiPackages: Set<String> = emptySet(),
    val broker: ConfirmationBroker = ConfirmationBroker(),
    val prompt: UserConfirmationPrompt,
)

@Serializable
data class OpenAiChatMessage(
    val role: String,
    val content: String,
)

@Serializable
data class OpenAiChatRequest(
    val model: String,
    val messages: List<OpenAiChatMessage>,
    @SerialName("max_tokens") val maxTokens: Int? = null,
    val temperature: Double? = null,
    val stream: Boolean = false,
)

@Serializable
data class OpenAiChatChoice(
    val index: Int = 0,
    val message: OpenAiChatMessage? = null,
    @SerialName("finish_reason") val finishReason: String? = null,
)

@Serializable
data class OpenAiUsage(
    @SerialName("prompt_tokens") val promptTokens: Int? = null,
    @SerialName("completion_tokens") val completionTokens: Int? = null,
    @SerialName("total_tokens") val totalTokens: Int? = null,
)

@Serializable
data class OpenAiChatResponse(
    val id: String? = null,
    val model: String? = null,
    val choices: List<OpenAiChatChoice> = emptyList(),
    val usage: OpenAiUsage? = null,
)

sealed interface OpenAiChatResult {
    data class Success(
        val content: String,
        val model: String?,
        val finishReason: String?,
        val usage: OpenAiUsage?,
        val auditReceipt: AuditReceipt,
    ) : OpenAiChatResult

    data class Denied(
        val auditReceipt: AuditReceipt,
        val reason: String,
    ) : OpenAiChatResult

    sealed interface Failure : OpenAiChatResult {
        val detail: String

        data class InvalidEndpoint(override val detail: String) : Failure
        data class MissingSecret(override val detail: String) : Failure
        data class Timeout(override val detail: String) : Failure
        data class ResponseTooLarge(override val detail: String) : Failure
        data class HttpError(val code: Int, override val detail: String) : Failure
        data class NetworkError(override val detail: String) : Failure
        data class InvalidResponse(override val detail: String) : Failure
    }
}

/**
 * Pure-Kotlin OpenAI-compatible `POST /v1/chat/completions` transport following repository
 * security conventions from [WebFetch] and [CfAccess]:
 * - HTTPS and public-IP only by default, with explicit [OpenAiCompatEndpointConfig.allowLocalLoopback]
 *   opt-in for local loopback servers (`127.0.0.1`, `localhost`, `::1`).
 * - Direct connection (`Proxy.NO_PROXY`), redirects disabled, and DNS address verification.
 * - Explicit `connectTimeout`, `readTimeout`, and overall `callTimeout`.
 * - Per-request `Authorization: Bearer` header attached on [Request.Builder], never via network
 *   interceptors and never logged or echoed in errors.
 * - Bounded response body reading capped at [OpenAiCompatEndpointConfig.maxResponseBytes].
 * - Fail-closed confirmation gate via [ConfirmationBroker] before any outbound HTTP call.
 */
class OpenAiCompatChatTransport(
    private val config: OpenAiCompatEndpointConfig,
    private val secretResolver: SecretHandleResolver = SecretHandleResolver { null },
    private val confirmationPolicy: OutboundChatConfirmationPolicy,
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val addressAllowed: ((InetAddress) -> Boolean)? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    base: OkHttpClient = OkHttpClient(),
) {
    /**
     * OkHttp client configured with explicit timeouts, disabled redirects, no proxy, and
     * DNS-level address policy enforcement. Zero auth interceptors are attached.
     */
    val client: OkHttpClient = base.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(config.connectTimeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(config.readTimeoutMs, TimeUnit.MILLISECONDS)
        .callTimeout(config.callTimeoutMs, TimeUnit.MILLISECONDS)
        .pingInterval(CfAccess.DEFAULT_PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val all = resolve(hostname)
                val ok = all.filter(::isAddressPermitted)
                if (ok.isEmpty() || ok.size != all.size) {
                    throw IOException("Destination address rejected by network policy for $hostname")
                }
                return ok
            }
        })
        .build()

    /**
     * Validates and normalizes [config.baseUrl] into the target `POST /v1/chat/completions` URL,
     * returning either the normalized [HttpUrl] or a plain failure reason.
     */
    fun resolveCompletionsUrl(rawBaseUrl: String = config.baseUrl): Pair<HttpUrl?, String?> {
        val trimmed = rawBaseUrl.trim()
        val initialProblem = UrlCheck.problem(raw = trimmed, httpsOnly = false)
        if (initialProblem != null) {
            return null to initialProblem
        }
        val base = trimmed.toHttpUrlOrNull()
            ?: return null to "Invalid OpenAI-compatible base URL."
        if (!base.isHttps) {
            if (!config.allowLocalLoopback || !isLoopbackHost(base.host)) {
                return null to "Only https endpoints are allowed unless allowLocalLoopback is enabled for a loopback host."
            }
        }
        val builder = base.newBuilder().query(null).fragment(null)
        val pathSegments = base.pathSegments.filter { it.isNotEmpty() }
        val target = when {
            pathSegments.endsWithSegments("v1", "chat", "completions") -> builder.build()
            pathSegments.endsWithSegments("chat", "completions") -> builder.build()
            pathSegments.lastOrNull() == "v1" -> builder
                .addPathSegment("chat")
                .addPathSegment("completions")
                .build()
            else -> builder
                .addPathSegment("v1")
                .addPathSegment("chat")
                .addPathSegment("completions")
                .build()
        }
        return target to null
    }

    /** Sends a non-streaming OpenAI-compatible chat completions request from shared [ChatMsg] history. */
    suspend fun complete(
        history: List<ChatMsg>,
        maxTokens: Int? = null,
        temperature: Double? = null,
    ): OpenAiChatResult = completeMessages(
        messages = history.toOpenAiMessages(),
        maxTokens = maxTokens,
        temperature = temperature,
    )

    /** Sends a non-streaming OpenAI-compatible chat completions request. */
    suspend fun completeMessages(
        messages: List<OpenAiChatMessage>,
        maxTokens: Int? = null,
        temperature: Double? = null,
    ): OpenAiChatResult = withContext(Dispatchers.IO) {
        if (config.model.isBlank()) {
            return@withContext OpenAiChatResult.Failure.InvalidEndpoint("Model name must not be blank.")
        }
        if (messages.isEmpty()) {
            return@withContext OpenAiChatResult.Failure.InvalidEndpoint("At least one chat message is required.")
        }

        val (endpointUrl, urlError) = resolveCompletionsUrl()
        if (endpointUrl == null) {
            return@withContext OpenAiChatResult.Failure.InvalidEndpoint(urlError ?: "Invalid endpoint URL.")
        }

        val requestPayload = OpenAiChatRequest(
            model = config.model.trim(),
            messages = messages,
            maxTokens = maxTokens,
            temperature = temperature,
            stream = false,
        )
        val requestJson = JSON.encodeToString(requestPayload)

        // Gate outbound egress via ConfirmationBroker before resolving secrets or touching the network.
        val screenPayload = ScreenContextPayload.bounded(
            packageName = confirmationPolicy.sourcePackage,
            redactedText = requestJson,
            nodeCount = messages.size,
            capturedAtEpochMs = clockMs(),
        )
        val receipt = confirmationPolicy.broker.authorize(
            payload = screenPayload,
            connector = confirmationPolicy.connector,
            destination = endpointUrl.redactForAudit(),
            privateMode = confirmationPolicy.privateMode,
            neverAiPackages = confirmationPolicy.neverAiPackages,
            prompt = confirmationPolicy.prompt,
        )
        if (!receipt.approved) {
            return@withContext OpenAiChatResult.Denied(
                auditReceipt = receipt,
                reason = "Outbound chat completion denied (${receipt.status}).",
            )
        }

        val bearerSecret = resolveSecretOrNull()
        if (config.requireAuth && bearerSecret.isNullOrBlank()) {
            return@withContext OpenAiChatResult.Failure.MissingSecret(
                "Missing API key for configured secret handle.",
            )
        }

        val requestBuilder = Request.Builder()
            .url(endpointUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json; charset=utf-8")
            .post(requestJson.toRequestBody(JSON_MEDIA_TYPE))

        if (!bearerSecret.isNullOrBlank()) {
            requestBuilder.header("Authorization", "Bearer $bearerSecret")
        }

        try {
            client.newCall(requestBuilder.build()).execute().use { response ->
                if (response.isRedirect) {
                    return@withContext OpenAiChatResult.Failure.HttpError(
                        code = response.code,
                        detail = "Redirect refused (HTTP ${response.code}).",
                    )
                }
                val source = response.body.source()
                val limit = config.maxResponseBytes
                source.request(limit + 1)
                if (source.buffer.size > limit) {
                    return@withContext OpenAiChatResult.Failure.ResponseTooLarge(
                        "Response exceeded ${limit} byte safety limit.",
                    )
                }
                val rawBody = source.buffer.readUtf8()

                if (!response.isSuccessful) {
                    val safeSnippet = redactSecret(rawBody.take(MAX_ERROR_CHARS), bearerSecret)
                        .replace('\n', ' ')
                        .trim()
                    val detail = if (safeSnippet.isNotEmpty()) {
                        "HTTP ${response.code}: $safeSnippet"
                    } else {
                        "HTTP ${response.code}"
                    }
                    return@withContext OpenAiChatResult.Failure.HttpError(
                        code = response.code,
                        detail = detail,
                    )
                }

                val parsed = try {
                    JSON.decodeFromString<OpenAiChatResponse>(rawBody)
                } catch (e: Exception) {
                    return@withContext OpenAiChatResult.Failure.InvalidResponse(
                        "Malformed JSON response from chat completions endpoint.",
                    )
                }

                val firstChoice = parsed.choices.firstOrNull()
                val content = firstChoice?.message?.content
                    ?: return@withContext OpenAiChatResult.Failure.InvalidResponse(
                        "Chat completions response contained no assistant message.",
                    )

                OpenAiChatResult.Success(
                    content = content,
                    model = parsed.model ?: config.model.trim(),
                    finishReason = firstChoice.finishReason,
                    usage = parsed.usage,
                    auditReceipt = receipt,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SocketTimeoutException) {
            OpenAiChatResult.Failure.Timeout(
                redactSecret(e.message ?: "Request timed out", bearerSecret),
            )
        } catch (e: InterruptedIOException) {
            OpenAiChatResult.Failure.Timeout(
                redactSecret(e.message ?: "Call timed out", bearerSecret),
            )
        } catch (e: IOException) {
            OpenAiChatResult.Failure.NetworkError(
                redactSecret(e.message ?: e.javaClass.simpleName, bearerSecret),
            )
        }
    }

    private suspend fun resolveSecretOrNull(): String? {
        val handle = config.secretHandle?.trim().orEmpty()
        if (handle.isEmpty()) return null
        return try {
            secretResolver.resolve(handle)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun isAddressPermitted(addr: InetAddress): Boolean {
        addressAllowed?.let { return it(addr) }
        if (WebFetch.isPublicAddress(addr)) return true
        return config.allowLocalLoopback && addr.isLoopbackAddress
    }

    companion object {
        const val USER_AGENT = "LatticeEdge/1.0 (openai-compat-chat-transport)"
        const val MAX_ERROR_CHARS = 240
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }

        private fun HttpUrl.redactForAudit(): String =
            newBuilder().query(null).fragment(null).build().toString()

        private fun List<String>.endsWithSegments(vararg suffix: String): Boolean {
            if (size < suffix.size) return false
            val offset = size - suffix.size
            for (i in suffix.indices) {
                if (this[offset + i] != suffix[i]) return false
            }
            return true
        }

        private fun isLoopbackHost(host: String): Boolean {
            val h = host.lowercase()
            return h == "localhost" || h == "127.0.0.1" || h == "::1" || h == "[::1]"
        }

        internal fun redactSecret(text: String, secret: String?): String {
            var out = text
            if (!secret.isNullOrBlank()) {
                out = out.replace(secret, "[REDACTED]")
            }
            return out
        }

        /** Converts shared [ChatMsg] rows into OpenAI-compatible role/content messages. */
        fun List<ChatMsg>.toOpenAiMessages(): List<OpenAiChatMessage> = map { msg ->
            val role = when (msg.role) {
                Role.SYSTEM -> "system"
                Role.USER -> "user"
                Role.ASSISTANT -> "assistant"
                Role.TOOL -> "tool"
            }
            OpenAiChatMessage(role = role, content = msg.content)
        }
    }
}
