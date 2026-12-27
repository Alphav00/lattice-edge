package dev.lattice.edge.egress

import dev.lattice.edge.context.StructuredDispatchEnforcer
import dev.lattice.edge.context.StructuredDispatchEnforcer.EnforcementResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

enum class EgressStatus {
    QUEUED,
    SENT,
    PROPOSED,
    NOT_VERIFIED,
    PASS,
    FAILED,
}

data class BoardEgressEntry(
    val id: String,
    val targetSeat: String,
    val senderSeat: String,
    val message: String,
    val boldMove: String?,
    val payloadJson: String,
    val status: EgressStatus,
    val timestampUtc: String,
    val receiptId: String? = null,
    val detail: String? = null,
)

sealed class EgressSendResult {
    data class Accepted(val entry: BoardEgressEntry) : EgressSendResult()
    data class RejectedValidation(val reasons: List<String>) : EgressSendResult()
    data class TransportError(val message: String, val entry: BoardEgressEntry) : EgressSendResult()
}

interface BoardEgressTransport {
    val label: String
    fun send(entry: BoardEgressEntry): EgressSendResult
    fun fetchFeed(): List<BoardEgressEntry>
}

/**
 * In-memory loopback transport so Chi can exercise the full validate -> send -> receive
 * round-trip on-device with zero ADB or live backend dependencies.
 */
class LocalLoopbackTransport : BoardEgressTransport {
    override val label: String = "Local Loopback (in-memory)"
    private val feed = CopyOnWriteArrayList<BoardEgressEntry>()

    override fun send(entry: BoardEgressEntry): EgressSendResult {
        val sent = entry.copy(
            status = EgressStatus.SENT,
            receiptId = entry.receiptId ?: "loopback-${entry.id.take(8)}",
            detail = "Delivered to in-memory loopback transport",
        )
        val echoReceipt = entry.copy(
            id = "rcpt-${entry.id}",
            status = EgressStatus.NOT_VERIFIED,
            timestampUtc = Instant.now().toString(),
            receiptId = sent.receiptId,
            detail = "Loopback receipt awaiting independent S4_AUDITOR / HUMAN_AUTHORITY verification",
        )
        feed.add(0, echoReceipt)
        feed.add(1, sent)
        return EgressSendResult.Accepted(sent)
    }

    override fun fetchFeed(): List<BoardEgressEntry> = feed.toList()
}

/**
 * Secret-free configurable HTTP transport for live agency egress.
 * Caller supplies endpoint URL and an optional runtime auth-header lambda (no hardcoded tokens).
 */
class HttpBoardEgressTransport(
    val config: EndpointConfig,
) : BoardEgressTransport {
    data class EndpointConfig(
        val baseUrl: String,
        val connectTimeoutMs: Int = 5_000,
        val readTimeoutMs: Int = 10_000,
        val callTimeoutMs: Int = 30_000,
        val authHeaderProvider: () -> Pair<String, String>? = { null },
    )

    override val label: String = "Agency HTTP (${config.baseUrl.ifBlank { "unconfigured" }})"
    private val cachedFeed = CopyOnWriteArrayList<BoardEgressEntry>()

    /**
     * OkHttp client carrying an explicit overall call timeout so a hung call (including one kept
     * alive by SSE heartbeats) cannot stay open indefinitely. Auth stays off network interceptors.
     */
    val client = dev.lattice.edge.net.CfAccess.noRedirectClientBuilder(
        connectTimeoutMs = config.connectTimeoutMs.toLong(),
        readTimeoutMs = config.readTimeoutMs.toLong(),
        callTimeoutMs = config.callTimeoutMs.toLong(),
    ).build()

    val httpClient get() = client
    val okHttpClient get() = client
    val http get() = client
    val okHttp get() = client

    override fun send(entry: BoardEgressEntry): EgressSendResult {
        val base = config.baseUrl.trim().trimEnd('/')
        if (base.isEmpty()) {
            val failed = entry.copy(
                status = EgressStatus.FAILED,
                detail = "OFFLINE_UNCONFIGURED: set agency endpoint URL before sending live HTTP egress",
            )
            cachedFeed.add(0, failed)
            return EgressSendResult.TransportError(failed.detail!!, failed)
        }
        val request = try {
            val body = okhttp3.RequestBody.create(null, entry.payloadJson)
            val builder = okhttp3.Request.Builder()
                .url("$base/egress/dispatch")
                .post(body)
                .header("Content-Type", "application/json; charset=utf-8")
            config.authHeaderProvider()?.let { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) builder.header(k, v)
            }
            builder.build()
        } catch (e: Exception) {
            val failed = entry.copy(status = EgressStatus.FAILED, detail = "CONNECT_ERROR: ${e.message}")
            cachedFeed.add(0, failed)
            return EgressSendResult.TransportError(failed.detail!!, failed)
        }

        return try {
            client.newCall(request).execute().use { response ->
                val code = response.code
                if (code in 200..299) {
                    val sent = entry.copy(
                        status = EgressStatus.PROPOSED,
                        receiptId = response.header("X-Receipt-Id") ?: "http-$code-${entry.id.take(8)}",
                        detail = "HTTP $code accepted by agency endpoint",
                    )
                    cachedFeed.add(0, sent)
                    EgressSendResult.Accepted(sent)
                } else {
                    val failed = entry.copy(status = EgressStatus.FAILED, detail = "HTTP_$code: endpoint rejected payload")
                    cachedFeed.add(0, failed)
                    EgressSendResult.TransportError(failed.detail!!, failed)
                }
            }
        } catch (e: java.net.SocketTimeoutException) {
            val failed = entry.copy(status = EgressStatus.FAILED, detail = "TIMEOUT: ${e.message ?: "request timed out"}")
            cachedFeed.add(0, failed)
            EgressSendResult.TransportError(failed.detail!!, failed)
        } catch (e: java.io.InterruptedIOException) {
            val failed = entry.copy(status = EgressStatus.FAILED, detail = "TIMEOUT: ${e.message ?: "request timed out"}")
            cachedFeed.add(0, failed)
            EgressSendResult.TransportError(failed.detail!!, failed)
        } catch (e: java.io.IOException) {
            val failed = entry.copy(status = EgressStatus.FAILED, detail = "OFFLINE_IO: ${e.message ?: "network unreachable"}")
            cachedFeed.add(0, failed)
            EgressSendResult.TransportError(failed.detail!!, failed)
        }
    }

    override fun fetchFeed(): List<BoardEgressEntry> = cachedFeed.toList()
}

/**
 * Pure-Kotlin send-validate-enqueue-receive controller enforcing the final locked v2.2 contract
 * BEFORE any payload reaches [transport].
 */
class BoardEgressController(
    val transport: BoardEgressTransport = LocalLoopbackTransport(),
    private val senderSeat: String = "HUMAN_AUTHORITY",
    private val defaultCommitSha: String = "24b683dded8484bbee4d9f391ba3fe6202ac94bb",
    private val defaultParentTraceSha256: String = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
) {
    fun buildEnvelopeJson(
        targetSeat: String,
        message: String,
        boldMove: String?,
    ): String {
        val cleanBold = boldMove?.takeIf { it.isNotEmpty() }
        val json: JsonObject = buildJsonObject {
            put("schema_version", JsonPrimitive(StructuredDispatchEnforcer.SCHEMA_VERSION))
            put("loop_stage", JsonPrimitive("loop1_build"))
            put("dag_node", JsonPrimitive("BOARD-EGRESS-V1"))
            put("commit_sha", JsonPrimitive(defaultCommitSha))
            put("parent_trace_sha256", JsonPrimitive(defaultParentTraceSha256))
            put("verdict", JsonPrimitive("HOLD"))
            put("max_retries", JsonPrimitive(2))
            put("issued_tools", JsonArray(listOf(JsonPrimitive("board:egress-compose-v1"))))
            put("agent_role", JsonPrimitive(senderSeat))
            put("traveling_summary", JsonPrimitive(message.trim().ifEmpty { " " }))
            put("winning_strategy", JsonPrimitive("Direct native Compose egress validated locally against locked v2.2 before send."))
            put("lead_gaining_move", JsonPrimitive("Fail closed on invalid seats or payloads before hitting any agency endpoint."))
            if (cleanBold != null) {
                put("bold_move", JsonPrimitive(cleanBold))
            }
            put("key_entities", JsonArray(listOf(JsonPrimitive("Alphav00/lattice-edge"), JsonPrimitive(targetSeat))))
            put(
                "winning_messages",
                buildJsonObject {
                    put(targetSeat, JsonPrimitive(message))
                },
            )
        }
        return json.toString()
    }

    fun send(
        targetSeat: String,
        message: String,
        boldMove: String? = null,
    ): EgressSendResult {
        val nowMs = System.currentTimeMillis()
        val nowIso = Instant.ofEpochMilli(nowMs).toString()
        val payloadJson = buildEnvelopeJson(targetSeat = targetSeat, message = message, boldMove = boldMove)

        val validation = StructuredDispatchEnforcer.inspectNotification(
            sourcePackage = "dev.lattice.edge.board",
            rawText = payloadJson,
            receivedAtMs = nowMs,
            isSignedPayload = true,
        )

        when (validation) {
            is EnforcementResult.Invalid -> {
                val reasons = validation.violations.map { v -> if (v.code != null) "${v.field} [${v.code}]: ${v.reason}" else "${v.field}: ${v.reason}" }
                return EgressSendResult.RejectedValidation(reasons)
            }
            is EnforcementResult.Malformed -> {
                return EgressSendResult.RejectedValidation(listOf("malformed: ${validation.reason}"))
            }
            is EnforcementResult.Ignored -> {
                return EgressSendResult.RejectedValidation(listOf("ignored: ${validation.reason}"))
            }
            is EnforcementResult.Valid -> {
                val queued = BoardEgressEntry(
                    id = UUID.randomUUID().toString(),
                    targetSeat = targetSeat,
                    senderSeat = senderSeat,
                    message = message.trim(),
                    boldMove = validation.payload.boldMove,
                    payloadJson = payloadJson,
                    status = EgressStatus.QUEUED,
                    timestampUtc = nowIso,
                )
                return transport.send(queued)
            }
        }
    }

    fun feed(): List<BoardEgressEntry> = transport.fetchFeed()
}
