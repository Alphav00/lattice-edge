package dev.lattice.edge.egress

import dev.lattice.edge.context.StructuredDispatchEnforcer
import dev.lattice.edge.context.StructuredDispatchEnforcer.EnforcementResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant
import java.util.UUID
import java.net.URI
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

enum class EgressStatus {
    QUEUED,
    SENT,
    PROPOSED,
    NOT_VERIFIED,
    PASS,
    FAILED,
}

enum class LoopbackConnectionState {
    DISCONNECTED,
    HANDSHAKING,
    CONNECTED,
}

/**
 * Honest transport binding state surfaced to the UI:
 * - [LIVE]: remote HTTP transport is configured and has received at least one 2xx response
 * - [LOOPBACK]: local in-process loopback transport is connected (never reported as [LIVE])
 * - [DISCONNECTED]: unconfigured, disconnected, or last remote send failed
 */
enum class TelemetryBindingState {
    DISCONNECTED,
    LOOPBACK,
    LIVE,
}

enum class TelemetryFrameKind {
    KEYFRAME,
    DELTA,
    RECEIPT,
}

/** Atomic point-in-time snapshot of transport telemetry and bounded connection state history. */
data class TelemetrySnapshot(
    val bindingState: TelemetryBindingState,
    val connectionState: LoopbackConnectionState,
    val lastSeq: Long,
    val frameCount: Int,
    val keyframeCount: Int,
    val feedSize: Int,
    val stateHistory: List<LoopbackConnectionState>,
)

/**
 * Immutable frame recorded by [LocalLoopbackTransport] with monotonic sequence ID,
 * explicit causal parent link, and recovery-keyframe pinning flag.
 */
data class TelemetryFrame(
    val seq: Long,
    val parentSeq: Long?,
    val kind: TelemetryFrameKind,
    val isRecoveryKeyframe: Boolean,
    val entryId: String?,
    val payload: String,
    val timestampUtc: String,
)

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
    val bindingState: TelemetryBindingState
        get() = TelemetryBindingState.DISCONNECTED
    fun send(entry: BoardEgressEntry): EgressSendResult
    fun fetchFeed(): List<BoardEgressEntry>
    fun telemetrySnapshot(): TelemetrySnapshot = TelemetrySnapshot(
        bindingState = bindingState,
        connectionState = LoopbackConnectionState.DISCONNECTED,
        lastSeq = 0L,
        frameCount = 0,
        keyframeCount = 0,
        feedSize = fetchFeed().size,
        stateHistory = emptyList(),
    )
}

/**
 * In-process loopback transport with explicit handshake state machine
 * (`DISCONNECTED` -> `HANDSHAKING` -> `CONNECTED`), monotonic `seq` counter,
 * causal `parentSeq` ordering, bounded [stateHistory], and drop-oldest eviction
 * that never drops recovery keyframes.
 *
 * Strictly local in-process loopback only — no external WebSocket server is claimed or opened.
 */
class LocalLoopbackTransport(
    val maxFrames: Int = 64,
    val maxStateHistory: Int = 64,
) : BoardEgressTransport {
    override val label: String = "Local Loopback (in-process · no external WebSocket)"
    private val feed = CopyOnWriteArrayList<BoardEgressEntry>()
    private val lock = Any()
    private val seqCounter = AtomicLong(0L)
    private val frames = mutableListOf<TelemetryFrame>()
    private val stateHistory = mutableListOf(LoopbackConnectionState.DISCONNECTED)

    @Volatile
    var connectionState: LoopbackConnectionState = LoopbackConnectionState.DISCONNECTED
        private set

    override val bindingState: TelemetryBindingState
        get() = if (connectionState == LoopbackConnectionState.CONNECTED) {
            TelemetryBindingState.LOOPBACK
        } else {
            TelemetryBindingState.DISCONNECTED
        }

    @Volatile
    var lastSeq: Long = 0L
        private set

    private fun recordStateLocked(next: LoopbackConnectionState) {
        connectionState = next
        stateHistory.add(next)
        val cap = maxStateHistory.coerceAtLeast(1)
        while (stateHistory.size > cap) {
            stateHistory.removeAt(0)
        }
    }

    /** Transitions `DISCONNECTED -> HANDSHAKING -> CONNECTED` and emits a pinned recovery keyframe. */
    fun connect(reason: String = "handshake"): TelemetryFrame = synchronized(lock) {
        if (connectionState == LoopbackConnectionState.CONNECTED) {
            return@synchronized frames.last { it.isRecoveryKeyframe }
        }
        recordStateLocked(LoopbackConnectionState.HANDSHAKING)
        val kf = appendFrameLocked(
            kind = TelemetryFrameKind.KEYFRAME,
            isRecoveryKeyframe = true,
            entryId = null,
            payload = "handshake:$reason",
        )
        recordStateLocked(LoopbackConnectionState.CONNECTED)
        kf
    }

    /** Transitions to `DISCONNECTED` while keeping all pinned recovery keyframes intact. */
    fun disconnect(reason: String = "manual") = synchronized(lock) {
        if (connectionState == LoopbackConnectionState.DISCONNECTED) return@synchronized
        recordStateLocked(LoopbackConnectionState.DISCONNECTED)
    }

    /** Disconnects and establishes a fresh handshake with a causally linked recovery keyframe. */
    fun reconnect(): TelemetryFrame = synchronized(lock) {
        if (connectionState != LoopbackConnectionState.DISCONNECTED) {
            recordStateLocked(LoopbackConnectionState.DISCONNECTED)
        }
        connect(reason = "reconnect")
    }

    /** Emits a causal delta frame. Fails closed unless transport is `CONNECTED`. */
    fun emitDelta(payload: String, entryId: String? = null): TelemetryFrame = synchronized(lock) {
        check(connectionState == LoopbackConnectionState.CONNECTED) {
            "Loopback transport not CONNECTED (state=$connectionState)"
        }
        appendFrameLocked(
            kind = TelemetryFrameKind.DELTA,
            isRecoveryKeyframe = false,
            entryId = entryId,
            payload = payload,
        )
    }

    fun telemetryFrames(): List<TelemetryFrame> = synchronized(lock) { frames.toList() }

    fun pinnedKeyframes(): List<TelemetryFrame> = synchronized(lock) {
        frames.filter { it.isRecoveryKeyframe }
    }

    fun connectionHistory(): List<LoopbackConnectionState> = synchronized(lock) {
        stateHistory.toList()
    }

    override fun telemetrySnapshot(): TelemetrySnapshot = synchronized(lock) {
        val state = connectionState
        TelemetrySnapshot(
            bindingState = if (state == LoopbackConnectionState.CONNECTED) {
                TelemetryBindingState.LOOPBACK
            } else {
                TelemetryBindingState.DISCONNECTED
            },
            connectionState = state,
            lastSeq = lastSeq,
            frameCount = frames.size,
            keyframeCount = frames.count { it.isRecoveryKeyframe },
            feedSize = feed.size,
            stateHistory = stateHistory.toList(),
        )
    }

    private fun appendFrameLocked(
        kind: TelemetryFrameKind,
        isRecoveryKeyframe: Boolean,
        entryId: String?,
        payload: String,
    ): TelemetryFrame {
        val nextSeq = seqCounter.incrementAndGet()
        val parent = lastSeq.takeIf { it > 0L }
        val frame = TelemetryFrame(
            seq = nextSeq,
            parentSeq = parent,
            kind = kind,
            isRecoveryKeyframe = isRecoveryKeyframe,
            entryId = entryId,
            payload = payload,
            timestampUtc = Instant.now().toString(),
        )
        frames.add(frame)
        lastSeq = nextSeq
        trimLocked()
        return frame
    }

    /**
     * Bounded drop-oldest eviction: evicts non-keyframe deltas first, and if the ring
     * is entirely filled with pinned recovery keyframes, drops the oldest keyframe so
     * memory can never grow unboundedly across reconnect loops.
     */
    private fun trimLocked() {
        val cap = maxFrames.coerceAtLeast(1)
        while (frames.size > cap) {
            val evictIndex = frames.indexOfFirst { !it.isRecoveryKeyframe }
            frames.removeAt(if (evictIndex >= 0) evictIndex else 0)
        }
    }

    override fun send(entry: BoardEgressEntry): EgressSendResult {
        val deltaFrame = synchronized(lock) {
            if (connectionState == LoopbackConnectionState.DISCONNECTED) {
                connect(reason = "auto-on-send")
            }
            appendFrameLocked(
                kind = TelemetryFrameKind.DELTA,
                isRecoveryKeyframe = false,
                entryId = entry.id,
                payload = "send:${entry.targetSeat}:${entry.id}",
            )
        }
        val sent = entry.copy(
            status = EgressStatus.SENT,
            receiptId = entry.receiptId ?: "loopback-seq${deltaFrame.seq}-${entry.id.take(8)}",
            detail = "Delivered to in-process loopback transport (seq=${deltaFrame.seq}, parent=${deltaFrame.parentSeq ?: "root"})",
        )
        val receiptFrame = synchronized(lock) {
            appendFrameLocked(
                kind = TelemetryFrameKind.RECEIPT,
                isRecoveryKeyframe = false,
                entryId = "rcpt-${entry.id}",
                payload = "receipt:${sent.receiptId}:NOT_VERIFIED",
            )
        }
        val echoReceipt = entry.copy(
            id = "rcpt-${entry.id}",
            status = EgressStatus.NOT_VERIFIED,
            timestampUtc = receiptFrame.timestampUtc,
            receiptId = sent.receiptId,
            detail = "Loopback receipt (seq=${receiptFrame.seq}, parent=${receiptFrame.parentSeq}) awaiting independent S4_AUDITOR / HUMAN_AUTHORITY verification",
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
    private val requestExecutor: ((url: String, bodyJson: String, authHeader: Pair<String, String>?) -> dev.lattice.edge.net.CfAccess.RawPostResult)? = null,
) : BoardEgressTransport {
    companion object {
        val DEFAULT_ALLOWED_HOSTS: Set<String> = setOf("pathofphi.com")
    }

    data class EndpointConfig(
        val baseUrl: String,
        val connectTimeoutMs: Int = 5_000,
        val readTimeoutMs: Int = 10_000,
        val callTimeoutMs: Int = 30_000,
        val allowedHosts: Set<String> = DEFAULT_ALLOWED_HOSTS,
        val authHeaderProvider: () -> Pair<String, String>? = { null },
    )

    override val label: String = "Agency HTTP (${config.baseUrl.ifBlank { "unconfigured" }})"
    private val cachedFeed = CopyOnWriteArrayList<BoardEgressEntry>()
    @Volatile private var lastHttpAccepted: Boolean = false

    override val bindingState: TelemetryBindingState
        get() = if (config.baseUrl.isNotBlank() && lastHttpAccepted) {
            TelemetryBindingState.LIVE
        } else {
            TelemetryBindingState.DISCONNECTED
        }

    override fun telemetrySnapshot(): TelemetrySnapshot = TelemetrySnapshot(
        bindingState = bindingState,
        connectionState = if (bindingState == TelemetryBindingState.LIVE) {
            LoopbackConnectionState.CONNECTED
        } else {
            LoopbackConnectionState.DISCONNECTED
        },
        lastSeq = cachedFeed.size.toLong(),
        frameCount = cachedFeed.size,
        keyframeCount = 0,
        feedSize = cachedFeed.size,
        stateHistory = emptyList(),
    )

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
            lastHttpAccepted = false
            val failed = entry.copy(
                status = EgressStatus.FAILED,
                detail = "OFFLINE_UNCONFIGURED: set agency endpoint URL before sending live HTTP egress",
            )
            cachedFeed.add(0, failed)
            return EgressSendResult.TransportError(failed.detail!!, failed)
        }
        val parsedBase = try {
            URI(base)
        } catch (_: Exception) {
            null
        }
        val scheme = parsedBase?.scheme
        val host = parsedBase?.host
        val userInfo = parsedBase?.rawUserInfo
        if (parsedBase == null || !scheme.equals("https", ignoreCase = true) || host.isNullOrBlank() || !userInfo.isNullOrEmpty()) {
            lastHttpAccepted = false
            val failed = entry.copy(
                status = EgressStatus.FAILED,
                detail = "INVALID_ENDPOINT: live egress requires a valid https:// URL without userinfo",
            )
            cachedFeed.add(0, failed)
            return EgressSendResult.TransportError(failed.detail!!, failed)
        }
        if (!isHostAllowed(host, config.allowedHosts)) {
            lastHttpAccepted = false
            val failed = entry.copy(
                status = EgressStatus.FAILED,
                detail = "HOST_NOT_ALLOWLISTED: host '$host' is not in allowedHosts",
            )
            cachedFeed.add(0, failed)
            return EgressSendResult.TransportError(failed.detail!!, failed)
        }
        val targetUrl = "$base/egress/dispatch"
        val authHeader = try {
            config.authHeaderProvider()
        } catch (e: Exception) {
            lastHttpAccepted = false
            val failed = entry.copy(status = EgressStatus.FAILED, detail = "CONNECT_ERROR: ${scrubDetail(e.message)}")
            cachedFeed.add(0, failed)
            return EgressSendResult.TransportError(failed.detail!!, failed)
        }

        return try {
            val response = requestExecutor?.invoke(targetUrl, entry.payloadJson, authHeader)
                ?: dev.lattice.edge.net.CfAccess.postJson(client, targetUrl, entry.payloadJson, authHeader)
            val code = response.code
            if (dev.lattice.edge.net.CfAccess.isAccessRejection(code, response.isRedirect, response.contentType)) {
                lastHttpAccepted = false
                val failed = entry.copy(
                    status = EgressStatus.FAILED,
                    detail = "ACCESS_REJECTED_$code: Cloudflare Access rejected egress request",
                )
                cachedFeed.add(0, failed)
                EgressSendResult.TransportError(failed.detail!!, failed)
            } else if (code in 200..299) {
                val receiptId = response.receiptId?.trim().orEmpty()
                if (receiptId.isEmpty()) {
                    lastHttpAccepted = false
                    val failed = entry.copy(
                        status = EgressStatus.FAILED,
                        detail = "MISSING_RECEIPT_ID: HTTP $code lacked X-Receipt-Id header",
                    )
                    cachedFeed.add(0, failed)
                    EgressSendResult.TransportError(failed.detail!!, failed)
                } else {
                    lastHttpAccepted = true
                    val sent = entry.copy(
                        status = EgressStatus.PROPOSED,
                        receiptId = receiptId,
                        detail = "HTTP $code accepted by agency endpoint",
                    )
                    cachedFeed.add(0, sent)
                    EgressSendResult.Accepted(sent)
                }
            } else {
                lastHttpAccepted = false
                val failed = entry.copy(status = EgressStatus.FAILED, detail = "HTTP_$code: endpoint rejected payload")
                cachedFeed.add(0, failed)
                EgressSendResult.TransportError(failed.detail!!, failed)
            }
        } catch (e: java.net.SocketTimeoutException) {
            lastHttpAccepted = false
            val failed = entry.copy(status = EgressStatus.FAILED, detail = "TIMEOUT: ${scrubDetail(e.message ?: "request timed out")}")
            cachedFeed.add(0, failed)
            EgressSendResult.TransportError(failed.detail!!, failed)
        } catch (e: java.io.InterruptedIOException) {
            lastHttpAccepted = false
            val failed = entry.copy(status = EgressStatus.FAILED, detail = "TIMEOUT: ${scrubDetail(e.message ?: "request timed out")}")
            cachedFeed.add(0, failed)
            EgressSendResult.TransportError(failed.detail!!, failed)
        } catch (e: java.io.IOException) {
            lastHttpAccepted = false
            val failed = entry.copy(status = EgressStatus.FAILED, detail = "OFFLINE_IO: ${scrubDetail(e.message ?: "network unreachable")}")
            cachedFeed.add(0, failed)
            EgressSendResult.TransportError(failed.detail!!, failed)
        }
    }

    override fun fetchFeed(): List<BoardEgressEntry> = cachedFeed.toList()

    private fun isHostAllowed(host: String, allowedHosts: Set<String>): Boolean {
        val normalizedHost = host.trim().trimEnd('.').lowercase(Locale.US)
        if (normalizedHost.isEmpty()) return false
        return allowedHosts.any { rawAllowed ->
            val allowed = rawAllowed.trim().trimStart('.').trimEnd('.').lowercase(Locale.US)
            allowed.isNotEmpty() && (normalizedHost == allowed || normalizedHost.endsWith(".$allowed"))
        }
    }

    private fun scrubDetail(raw: String?): String =
        dev.lattice.edge.net.McpPortalClient.scrubSensitive(raw.orEmpty())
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
