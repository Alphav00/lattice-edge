package dev.lattice.edge.net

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
 * - Rejects any mismatch between [AuditReceipt.sha256_12] and [ScreenContextPayload.sha256_12]
 * - Rejects any endpoint that is not exactly [AuditReceipt.destination] (the URL the user approved)
 * - Rejects any non-https endpoint; plain http is allowed only for loopback hosts and only when
 *   [allowLoopbackHttp] is set (local test servers), never by default
 * - Consumes each [AuditReceipt.receiptId] atomically before the network call: a receipt is
 *   single-use per client instance, so a replayed receipt is refused even if the first send failed
 * - Uses [CfAccess.noRedirectClientBuilder] with bounded timeouts (`1500ms` RPC wait / `10s` HTTP timeout)
 * - Returns [McpDispatchResult.NotVerified] (`not_verified`) on 401/403/redirect/timeout/network failure
 */
class McpPortalClient(
    private val client: OkHttpClient = defaultClient(),
    private val json: Json = Json { encodeDefaults = true; ignoreUnknownKeys = true },
    private val allowLoopbackHttp: Boolean = false,
) {
    private val consumedReceiptIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    suspend fun dispatchScreenContext(
        endpointUrl: String,
        payload: ScreenContextPayload,
        receipt: AuditReceipt,
        cfAccessClientId: String? = null,
        cfAccessClientSecret: String? = null,
    ): McpDispatchResult {
        if (!receipt.approved || receipt.status != AuditReceiptStatus.CONFIRMED) {
            return McpDispatchResult.NotVerified(
                reason = "Authorization receipt not confirmed (${receipt.status})",
            )
        }
        if (receipt.sha256_12 != payload.sha256_12) {
            return McpDispatchResult.NotVerified(
                reason = "AuditReceipt sha256_12 mismatch against ScreenContextPayload",
            )
        }
        if (receipt.destination != endpointUrl) {
            return McpDispatchResult.NotVerified(
                reason = "AuditReceipt destination does not match endpoint",
            )
        }
        val target = endpointUrl.toHttpUrlOrNull()
            ?: return McpDispatchResult.NotVerified(reason = "Endpoint URL is not a valid http(s) URL")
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

        if (receipt.connector == McpConnectorTarget.CLOUDFLARE_PORTAL) {
            if (cfAccessClientId.isNullOrBlank() || cfAccessClientSecret.isNullOrBlank()) {
                return McpDispatchResult.NotVerified(
                    reason = "Missing Cloudflare Access service token credentials",
                )
            }
            CfAccess.applyHeaders(requestBuilder, cfAccessClientId, cfAccessClientSecret)
        }

        if (!consumedReceiptIds.add(receipt.receiptId)) {
            return McpDispatchResult.NotVerified(reason = "AuditReceipt already used")
        }

        return withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(requestBuilder.build()).execute().use { response ->
                    when {
                        CfAccess.isAccessRejection(response) -> McpDispatchResult.NotVerified(
                            reason = "Cloudflare Access rejected request",
                            statusCode = response.code,
                        )
                        !response.isSuccessful -> McpDispatchResult.NotVerified(
                            reason = "MCP endpoint returned HTTP ${response.code}",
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
                    reason = err.message ?: "MCP transport failure",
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
        const val DEFAULT_CLOUDFLARE_PORTAL_URL = "https://lattice.pathofphi.com/mcp"
        const val RPC_WAIT_TIMEOUT_MS = 1_500L
        const val HTTP_TIMEOUT_MS = 10_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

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
