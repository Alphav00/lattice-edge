package dev.lattice.edge.tools

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class ConfirmationStatus {
    APPROVED,
    CACHED_GRANT,
    PRE_APPROVED_BYPASS,
    PENDING_QUEUED,
    DENIED,
    NO_UI,
}

data class AuditReceipt(
    val receiptId: String,
    val sessionId: String,
    val tool: String,
    val summarySha256_12: String,
    val status: ConfirmationStatus,
    val preApprovedBypass: Boolean,
    val cachedGrant: Boolean,
    val timestampMs: Long,
)

data class ConfirmationOutcome(
    val allowed: Boolean,
    val status: ConfirmationStatus,
    val requestId: Long? = null,
    val receipt: AuditReceipt,
)

/**
 * Bridges "a tool with side effects wants to run" to the in-app confirm dialog.
 *
 * Hardened invariants:
 * 1. Explicit pre-approved / non-interactive bypass flag with structured [AuditReceipt] logging.
 * 2. Decoupled approval wait state ([queued]) from short synchronous RPC timeouts ([rpcTimeoutMs]),
 *    returning [ConfirmationStatus.PENDING_QUEUED] without destroying the pending approval request.
 * 3. Session-scoped approval grant cache ([grantTtlMs]) and retry deduplication ([inflightByKey]).
 */
class ConfirmationBroker(
    private val timeoutMs: Long = 60_000L,
    private val rpcTimeoutMs: Long = 1_500L,
    private val approvalTtlMs: Long = 300_000L,
    private val grantTtlMs: Long = 900_000L,
    private val allowNonInteractiveBypass: Boolean = false,
    private val clock: () -> Long = System::currentTimeMillis,
    private val auditSink: (AuditReceipt) -> Unit = {},
) {
    data class Request(
        val id: Long,
        val tool: String,
        val summary: String,
        val sessionId: String = "default",
        val dedupeKey: String = "",
        val summarySha256_12: String = "",
        val createdAtMs: Long = 0L,
    ) {
        internal val answer = CompletableDeferred<Boolean>()
    }

    private data class CachedGrant(
        val sessionId: String,
        val tool: String,
        val summarySha256_12: String,
        val expiresAtMs: Long,
    )

    private val ids = AtomicLong()
    private val visibleScreens = AtomicInteger()

    private val queued = ConcurrentHashMap<Long, Request>()
    private val inflightByKey = ConcurrentHashMap<String, Request>()
    private val grantCache = ConcurrentHashMap<String, CachedGrant>()

    private val _pending = MutableStateFlow<Request?>(null)
    val pending: StateFlow<Request?> = _pending.asStateFlow()

    private val _queuedRequests = MutableStateFlow<List<Request>>(emptyList())
    val queuedRequests: StateFlow<List<Request>> = _queuedRequests.asStateFlow()

    private val _auditLog = MutableStateFlow<List<AuditReceipt>>(emptyList())
    val auditLog: StateFlow<List<AuditReceipt>> = _auditLog.asStateFlow()

    fun uiVisible(visible: Boolean) {
        if (visible) visibleScreens.incrementAndGet() else visibleScreens.updateAndGet { maxOf(0, it - 1) }
    }

    /** Legacy boolean API: waits up to [timeoutMs] for interactive confirmation. */
    suspend fun confirm(tool: String, summary: String): Boolean {
        return confirmWithOutcome(
            tool = tool,
            summary = summary,
            sessionId = "default",
            preApproved = false,
            rpcWaitMs = timeoutMs,
        ).allowed
    }

    /**
     * Evaluates confirmation with:
     * - explicit pre-approved / non-interactive bypass + audit receipt
     * - session-scoped grant cache
     * - retry deduplication
     * - decoupled short RPC wait ([rpcWaitMs]) vs. persistent queued approval state ([approvalTtlMs])
     */
    suspend fun confirmWithOutcome(
        tool: String,
        summary: String,
        sessionId: String = "default",
        preApproved: Boolean = false,
        rpcWaitMs: Long = rpcTimeoutMs,
        dedupeKey: String? = null,
    ): ConfirmationOutcome {
        val now = clock()
        pruneExpired(now)
        val normSession = sessionId.ifBlank { "default" }
        val summaryHash = sha256_12(summary)
        val cacheKey = "$normSession:$tool:$summaryHash"
        val effectiveDedupeKey = dedupeKey?.takeIf { it.isNotBlank() } ?: cacheKey

        // 1. Explicit pre-approved / non-interactive bypass flag
        if (preApproved || (allowNonInteractiveBypass && visibleScreens.get() == 0)) {
            val receipt = recordReceipt(
                sessionId = normSession,
                tool = tool,
                summarySha256_12 = summaryHash,
                status = ConfirmationStatus.PRE_APPROVED_BYPASS,
                preApprovedBypass = true,
                cachedGrant = false,
                now = now,
            )
            return ConfirmationOutcome(allowed = true, status = ConfirmationStatus.PRE_APPROVED_BYPASS, receipt = receipt)
        }

        // 2. Session-scoped approval grant cache
        val cached = grantCache[cacheKey]
        if (cached != null && cached.expiresAtMs > now) {
            val receipt = recordReceipt(
                sessionId = normSession,
                tool = tool,
                summarySha256_12 = summaryHash,
                status = ConfirmationStatus.CACHED_GRANT,
                preApprovedBypass = false,
                cachedGrant = true,
                now = now,
            )
            return ConfirmationOutcome(allowed = true, status = ConfirmationStatus.CACHED_GRANT, receipt = receipt)
        } else if (cached != null) {
            grantCache.remove(cacheKey, cached)
        }

        // 3. Non-interactive UI check (unless a matching request is already queued)
        val existing = inflightByKey[effectiveDedupeKey]
        if (existing == null && visibleScreens.get() == 0) {
            val receipt = recordReceipt(
                sessionId = normSession,
                tool = tool,
                summarySha256_12 = summaryHash,
                status = ConfirmationStatus.NO_UI,
                preApprovedBypass = false,
                cachedGrant = false,
                now = now,
            )
            return ConfirmationOutcome(allowed = false, status = ConfirmationStatus.NO_UI, receipt = receipt)
        }

        // 4. Retry deduplication: coalesce onto existing inflight request if present
        val req = existing ?: run {
            val created = Request(
                id = ids.incrementAndGet(),
                tool = tool,
                summary = summary,
                sessionId = normSession,
                dedupeKey = effectiveDedupeKey,
                summarySha256_12 = summaryHash,
                createdAtMs = now,
            )
            val raced = inflightByKey.putIfAbsent(effectiveDedupeKey, created)
            if (raced != null) {
                raced
            } else {
                queued[created.id] = created
                syncPendingStates()
                created
            }
        }

        // 5. Decoupled short synchronous RPC wait: do NOT cancel/clear [req] on timeout
        val decision = if (rpcWaitMs <= 0L) {
            if (req.answer.isCompleted) withTimeoutOrNull(1L) { req.answer.await() } else null
        } else {
            withTimeoutOrNull(rpcWaitMs) { req.answer.await() }
        }

        return when (decision) {
            true -> {
                val receipt = recordReceipt(
                    sessionId = normSession,
                    tool = tool,
                    summarySha256_12 = summaryHash,
                    status = ConfirmationStatus.APPROVED,
                    preApprovedBypass = false,
                    cachedGrant = false,
                    now = clock(),
                )
                ConfirmationOutcome(allowed = true, status = ConfirmationStatus.APPROVED, requestId = req.id, receipt = receipt)
            }
            false -> {
                val receipt = recordReceipt(
                    sessionId = normSession,
                    tool = tool,
                    summarySha256_12 = summaryHash,
                    status = ConfirmationStatus.DENIED,
                    preApprovedBypass = false,
                    cachedGrant = false,
                    now = clock(),
                )
                ConfirmationOutcome(allowed = false, status = ConfirmationStatus.DENIED, requestId = req.id, receipt = receipt)
            }
            null -> {
                val receipt = recordReceipt(
                    sessionId = normSession,
                    tool = tool,
                    summarySha256_12 = summaryHash,
                    status = ConfirmationStatus.PENDING_QUEUED,
                    preApprovedBypass = false,
                    cachedGrant = false,
                    now = clock(),
                )
                ConfirmationOutcome(allowed = false, status = ConfirmationStatus.PENDING_QUEUED, requestId = req.id, receipt = receipt)
            }
        }
    }

    fun answer(id: Long, allow: Boolean) {
        val req = queued.remove(id) ?: _pending.value?.takeIf { it.id == id } ?: return
        inflightByKey.remove(req.dedupeKey, req)
        if (allow) {
            val now = clock()
            val cacheKey = "${req.sessionId}:${req.tool}:${req.summarySha256_12}"
            grantCache[cacheKey] = CachedGrant(
                sessionId = req.sessionId,
                tool = req.tool,
                summarySha256_12 = req.summarySha256_12,
                expiresAtMs = now + grantTtlMs,
            )
        }
        req.answer.complete(allow)
        syncPendingStates()
    }

    fun invalidateSession(sessionId: String) {
        val normSession = sessionId.ifBlank { "default" }
        grantCache.entries.removeIf { it.value.sessionId == normSession }
        val toCancel = queued.values.filter { it.sessionId == normSession }
        for (req in toCancel) {
            queued.remove(req.id)
            inflightByKey.remove(req.dedupeKey, req)
            req.answer.complete(false)
        }
        syncPendingStates()
    }

    private fun pruneExpired(now: Long) {
        grantCache.entries.removeIf { it.value.expiresAtMs <= now }
        val expired = queued.values.filter { now - it.createdAtMs > approvalTtlMs }
        if (expired.isNotEmpty()) {
            for (req in expired) {
                queued.remove(req.id)
                inflightByKey.remove(req.dedupeKey, req)
                req.answer.complete(false)
            }
            syncPendingStates()
        }
    }

    private fun syncPendingStates() {
        val ordered = queued.values.sortedBy { it.id }
        _queuedRequests.value = ordered
        _pending.value = ordered.firstOrNull()
    }

    private fun recordReceipt(
        sessionId: String,
        tool: String,
        summarySha256_12: String,
        status: ConfirmationStatus,
        preApprovedBypass: Boolean,
        cachedGrant: Boolean,
        now: Long,
    ): AuditReceipt {
        val receipt = AuditReceipt(
            receiptId = UUID.randomUUID().toString(),
            sessionId = sessionId,
            tool = tool,
            summarySha256_12 = summarySha256_12,
            status = status,
            preApprovedBypass = preApprovedBypass,
            cachedGrant = cachedGrant,
            timestampMs = now,
        )
        auditSink(receipt)
        _auditLog.value = (_auditLog.value + receipt).takeLast(MAX_AUDIT_ENTRIES)
        return receipt
    }

    companion object {
        private const val MAX_AUDIT_ENTRIES = 200

        fun sha256_12(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(StandardCharsets.UTF_8))
            return digest.take(6).joinToString("") { "%02x".format(it) }
        }
    }
}
