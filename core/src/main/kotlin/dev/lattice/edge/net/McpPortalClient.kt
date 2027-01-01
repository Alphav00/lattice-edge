package dev.lattice.edge.net

import dev.lattice.edge.gate.GateResult
import dev.lattice.edge.gate.ZeroPlaceholderGate
import dev.lattice.edge.screen.AuditReceipt
import dev.lattice.edge.screen.AuditReceiptStatus
import dev.lattice.edge.screen.McpConnectorTarget
import dev.lattice.edge.screen.ScreenContextPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

@Serializable
data class McpScreenShareRequest(
    val schemaVersion: String,
    val receiptId: String,
    val sha256_12: String,
    val connector: McpConnectorTarget,
    val redactedText: String,
    val nodeCount: Int,
    val capturedAtEpochMs: Long,
)

sealed interface McpDispatchResult {
    data class Delivered(
        val statusCode: Int,
        val receiptSha256_12: String,
        val connector: McpConnectorTarget,
    ) : McpDispatchResult

    data class NotVerified(
        val reason: String,
        val statusCode: Int? = null,
        val verificationState: String = "not_verified",
    ) : McpDispatchResult
}

/**
 * Dual-connector MCP transport for `CHI-85` (`SYNAPSE`), supporting:
 * - `@Cloudflare Mcp Portal` (`https://lattice.pathofphi.com/mcp`) with `CF-Access-Client-Id` / `CF-Access-Client-Secret`
 * - `@Mcp Typescript Server On Vercel`
 *
 * Fail-closed invariants (`S7_FAIL_HANDLE`):
 * - Rejects any dispatch unless [AuditReceipt.approved] == true and [AuditReceipt.status] == [AuditReceiptStatus.CONFIRMED]
 * - Rejects malformed [AuditReceipt.sha256_12] (must be 12 lowercase hex chars) or non-positive [AuditReceipt.timestampMs]
 * - Rejects any mismatch between [AuditReceipt.sha256_12] and [ScreenContextPayload.sha256_12], and
 *   recomputes the digest from the payload's own fields as a second check behind
 *   [ScreenContextPayload]'s own init check, which already refuses to build a payload whose
 *   fields no longer match its stored digest
 * - Validates handshake headers via [CfAccess.validateHandshakeHeaders] when [handshakeNonce] is supplied
 * - Rejects any endpoint that is not exactly [AuditReceipt.destination] (the URL the user approved)
 * - Rejects any endpoint carrying userinfo (`user@host` or `user:password@host`)
 * - Rejects any non-https endpoint; plain http is allowed only for loopback hosts and only when
 *   the internal `allowLoopbackHttp` flag is set (local test servers), never by default
 * - Consumes each [AuditReceipt.receiptId] atomically just before the network call, so a replayed
 *   receipt is refused even if the first send failed. Refusals before that point (including missing
 *   Cloudflare Access credentials) leave the receipt unused.
 * - Never follows redirects: the dispatch client is derived from the given one with
 *   `followRedirects(false)` and `followSslRedirects(false)`, whatever client is injected
 * - Uses [CfAccess.noRedirectClientBuilder] with bounded timeouts (`1500ms` RPC wait / `10s` HTTP timeout)
 * - Returns [McpDispatchResult.NotVerified] (`not_verified`) on 401/403/redirect/malformed response/timeout/network failure
 *
 * Single use is tracked per client instance only: a receipt refused as used by one instance can
 * still be sent by another. Callers must share one [McpPortalClient] instance for every dispatch.
 */
class McpPortalClient internal constructor(
    private val allowLoopbackHttp: Boolean,
    client: OkHttpClient = defaultClient(),
    private val json: Json = defaultJson(),
) {
    constructor(
        client: OkHttpClient = defaultClient(),
        json: Json = defaultJson(),
    ) : this(allowLoopbackHttp = false, client = client, json = json)

    private val client: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val consumedReceiptIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    suspend fun dispatchScreenContext(
        endpointUrl: String,
        payload: ScreenContextPayload,
        receipt: AuditReceipt,
        cfAccessClientId: String? = null,
        cfAccessClientSecret: String? = null,
        handshakeNonce: String? = null,
    ): McpDispatchResult {
        if (!receipt.approved || receipt.status != AuditReceiptStatus.CONFIRMED) {
            return McpDispatchResult.NotVerified(
                reason = "Authorization receipt not confirmed (${receipt.status})",
            )
        }
        if (receipt.timestampMs <= 0L) {
            return McpDispatchResult.NotVerified(
                reason = "AuditReceipt timestampMs must be positive",
            )
        }
        if (!SHA256_12_REGEX.matches(receipt.sha256_12)) {
            return McpDispatchResult.NotVerified(
                reason = "AuditReceipt sha256_12 is malformed",
            )
        }
        if (receipt.sha256_12 != payload.sha256_12) {
            return McpDispatchResult.NotVerified(
                reason = "AuditReceipt sha256_12 mismatch against ScreenContextPayload",
            )
        }
        val recomputed = ScreenContextPayload.computeSha256_12(
            schemaVersion = payload.schemaVersion,
            packageName = payload.packageName,
            redactedText = payload.redactedText,
            nodeCount = payload.nodeCount,
            capturedAtEpochMs = payload.capturedAtEpochMs,
        )
        if (recomputed != receipt.sha256_12) {
            return McpDispatchResult.NotVerified(
                reason = "ScreenContextPayload fields do not match AuditReceipt sha256_12",
            )
        }
        for ((targetId, value) in listOf(
            "mcp.endpoint_url" to endpointUrl,
            "mcp.receipt_id" to receipt.receiptId,
            "mcp.destination" to receipt.destination,
        )) {
            when (val gate = ZeroPlaceholderGate.validatePreDispatch(value, targetId)) {
                is GateResult.HardStop -> return McpDispatchResult.NotVerified(
                    reason = "Zero-placeholder gate rejected $targetId (${gate.failure.gateId}/${gate.failure.code})",
                )
                is GateResult.Pass -> Unit
            }
        }
        if (receipt.destination != endpointUrl) {
            return McpDispatchResult.NotVerified(
                reason = "AuditReceipt destination does not match endpoint",
            )
        }
        val target = endpointUrl.toHttpUrlOrNull()
            ?: return McpDispatchResult.NotVerified(reason = "Endpoint URL is not a valid http(s) URL")
        if (target.username.isNotEmpty() || target.password.isNotEmpty()) {
            return McpDispatchResult.NotVerified(reason = "Endpoint URL must not carry userinfo")
        }
        if (!isTransportAllowed(target)) {
            return McpDispatchResult.NotVerified(reason = "Endpoint must use https")
        }

        val wireBody = json.encodeToString(
            McpScreenShareRequest(
                schemaVersion = payload.schemaVersion,
                receiptId = receipt.receiptId,
                sha256_12 = payload.sha256_12,
                connector = receipt.connector,
                redactedText = payload.redactedText,
                nodeCount = payload.nodeCount,
                capturedAtEpochMs = payload.capturedAtEpochMs,
            ),
        )

        val requestBuilder = Request.Builder()
            .url(target)
            .post(wireBody.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")

        if (handshakeNonce != null) {
            when (val hsGate = CfAccess.validateHandshakeHeaders(CfAccess.PROTOCOL_VERSION, handshakeNonce)) {
                is GateResult.HardStop -> return McpDispatchResult.NotVerified(
                    reason = "Handshake header rejected (${hsGate.failure.gateId}/${hsGate.failure.code})",
                )
                is GateResult.Pass -> {
                    val (version, nonce) = hsGate.value
                    requestBuilder
                        .header(CfAccess.HEADER_HANDSHAKE_PROTOCOL, version)
                        .header(CfAccess.HEADER_HANDSHAKE_NONCE, nonce)
                }
            }
        }

        if (receipt.connector == McpConnectorTarget.CLOUDFLARE_PORTAL) {
            when (val credGate = CfAccess.validateCredentials(cfAccessClientId, cfAccessClientSecret)) {
                is GateResult.HardStop -> return McpDispatchResult.NotVerified(
                    reason = if (credGate.failure.gateId == "ZP-04") {
                        "Missing Cloudflare Access service token credentials"
                    } else {
                        "Cloudflare Access credentials rejected (${credGate.failure.gateId}/${credGate.failure.code})"
                    },
                )
                is GateResult.Pass -> {
                    val (validId, validSecret) = credGate.value
                    CfAccess.applyHeaders(requestBuilder, validId, validSecret)
                }
            }
        }

        if (!consumedReceiptIds.add(receipt.receiptId)) {
            return McpDispatchResult.NotVerified(reason = "AuditReceipt already used")
        }

        return withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(requestBuilder.build()).execute().use { response ->
                    val rawContentType = response.header("Content-Type").orEmpty()
                    val mediaType = rawContentType.substringBefore(';').trim().lowercase()
                    val isSupportedContentType = mediaType == "application/json" ||
                        mediaType == "text/event-stream"
                    when {
                        CfAccess.isAccessRejection(response) -> McpDispatchResult.NotVerified(
                            reason = "Cloudflare Access rejected request",
                            statusCode = response.code,
                        )
                        !response.isSuccessful -> McpDispatchResult.NotVerified(
                            reason = "MCP endpoint returned HTTP ${response.code}",
                            statusCode = response.code,
                        )
                        !isSupportedContentType -> McpDispatchResult.NotVerified(
                            reason = "Malformed MCP response content-type: ${mediaType.ifEmpty { "missing" }}",
                            statusCode = response.code,
                        )
                        else -> McpDispatchResult.Delivered(
                            statusCode = response.code,
                            receiptSha256_12 = receipt.sha256_12,
                            connector = receipt.connector,
                        )
                    }
                }
            }.getOrElse { err ->
                McpDispatchResult.NotVerified(
                    reason = scrubSensitive(err.message ?: "MCP transport failure"),
                )
            }
        }
    }

    private fun isTransportAllowed(url: HttpUrl): Boolean = when {
        url.isHttps -> true
        allowLoopbackHttp -> url.host in LOOPBACK_HOSTS
        else -> false
    }

    companion object {
        private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "::1")
        private val SHA256_12_REGEX = Regex("^[0-9a-f]{12}$")
        private val SECRET_VALUE_REGEX = Regex(
            """(?i)(CF-Access-Client-Secret\s*[:=]\s*|Authorization\s*[:=]\s*Bearer\s+)([^\s,;"']+)"""
        )
        private val TOKEN_LITERAL_REGEX = Regex("""\b(ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|sk-[A-Za-z0-9_\-]{16,})\b""")

        internal fun scrubSensitive(raw: String): String =
            raw.replace(SECRET_VALUE_REGEX, "$1[REDACTED]")
                .replace(TOKEN_LITERAL_REGEX, "[REDACTED]")
        const val DEFAULT_CLOUDFLARE_PORTAL_URL = "https://lattice.pathofphi.com/mcp"
        const val RPC_WAIT_TIMEOUT_MS = 1_500L
        const val HTTP_TIMEOUT_MS = 10_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private fun defaultJson(): Json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

        fun defaultClient(
            rpcWaitTimeoutMs: Long = RPC_WAIT_TIMEOUT_MS,
            httpTimeoutMs: Long = HTTP_TIMEOUT_MS,
        ): OkHttpClient = CfAccess.noRedirectClientBuilder(
            connectTimeoutMs = rpcWaitTimeoutMs,
            readTimeoutMs = httpTimeoutMs,
        )
            .writeTimeout(httpTimeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(httpTimeoutMs, TimeUnit.MILLISECONDS)
            .build()
    }
}
