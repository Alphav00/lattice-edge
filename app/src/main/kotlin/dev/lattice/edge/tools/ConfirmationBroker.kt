package dev.lattice.edge.tools

import dev.lattice.edge.hash.Hashing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class ConfirmationStatus {
    APPROVED,

    /**
     * A queued approval was used: the user tapped Allow after the asking call had already returned
     * [PENDING_QUEUED], and this identical call (same session, tool and arguments) used that one
     * approval up. It is not a standing grant; the next identical call asks again.
     */
    CACHED_GRANT,
    PRE_APPROVED_BYPASS,
    PENDING_QUEUED,
    DENIED,
    NO_UI,
}

/**
 * One audit line per confirmation decision. [cachedGrant] is true exactly when [status] is
 * [ConfirmationStatus.CACHED_GRANT], that is when a queued approval was used, not a standing grant.
 */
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
 * Bridges "a tool with side effects wants to run" to the in-app confirm dialog, or to a notification
 * confirmation when the app screen is not visible and the assistant service provides that surface.
 *
 * Hardened invariants:
 * 1. Explicit pre-approved / non-interactive bypass flag with structured [AuditReceipt] logging.
 * 2. Decoupled approval wait state ([queued]) from short synchronous RPC timeouts ([rpcTimeoutMs]),
 *    returning [ConfirmationStatus.PENDING_QUEUED] without destroying the pending approval request.
 * 3. Single-use approvals ([approvals]): one tap lets exactly one call run. Each approval is bound
 *    to a key computed here from the session, the tool and the call's own arguments
 *    ([ToolCallApprovals.callKey]), never to an id the server sends. Identical calls asked while one
 *    prompt is open share that prompt ([inflightByKey]), but its approval still runs only one of them;
 *    the rest are asked again. An approval given after the asking call returned PENDING_QUEUED waits
 *    for the next identical call for at most [approvalTtlMs], then lapses. A prompt may itself stay
 *    open for up to [approvalTtlMs], so an approval can be used up to about twice [approvalTtlMs]
 *    (about 10 minutes by default) after the call first asked.
 * 4. One answer per prompt: [answer] grants at most once per request, however often or from however
 *    many threads it is called, and a denial revokes any live approval for the same call content.
 */
class ConfirmationBroker(
    private val timeoutMs: Long = 60_000L,
    private val rpcTimeoutMs: Long = 1_500L,
    private val approvalTtlMs: Long = 300_000L,
    private val allowNonInteractiveBypass: Boolean = false,
    private val clock: () -> Long = System::currentTimeMillis,
    private val auditSink: (AuditReceipt) -> Unit = {},
) {
    data class Request(
        val id: Long,
        val tool: String,
        val summary: String,
        val sessionId: String = "default",
        val callKey: String = "",
        val summarySha256_12: String = "",
        val createdAtMs: Long = 0L,
        /** Write-tool dialog heading (MCP write tools); null keeps the classic "Allow <tool>?" dialog. */
        val heading: String? = null,
        /** "<server> → <tool>" shown under the heading. */
        val targetLabel: String? = null,
        /** The call arguments shown as text under the target. */
        val argumentsText: String? = null,
    ) {
        internal val answer = CompletableDeferred<Boolean>()

        /** Set by the first [answer] call that acts on this request; any later one does nothing. */
        internal val answered = AtomicBoolean(false)
    }

    private val ids = AtomicLong()
    private val visibleScreens = AtomicInteger()
    private val externalConfirmationsAvailable = AtomicBoolean(false)

    private val queued = ConcurrentHashMap<Long, Request>()
    private val inflightByKey = ConcurrentHashMap<String, Request>()
    private val approvals = ToolCallApprovals(approvalTtlMs)
    /** Short-lived id -> link, so a supersede that arrives after the request left queued (because
     *  answer already granted) can still revoke the live approval. Kept for about [approvalTtlMs]. */
    private data class RecentLink(
        val callKey: String,
        val generation: Long,
        val sessionId: String,
        val timestampMs: Long,
    )
    private val recentCallKeys = ConcurrentHashMap<Long, RecentLink>()
    /** Per callKey generation of the latest grant, so a stale supersede cannot revoke a newer grant. */
    private val grantGenerationByKey = ConcurrentHashMap<String, Long>()
    private val nextGrantGeneration = AtomicLong()

    /** Serialises answering, cancelling and expiring requests, so each request is settled once. */
    private val answerLock = Any()

    private val _pending = MutableStateFlow<Request?>(null)
    val pending: StateFlow<Request?> = _pending.asStateFlow()

    private val _queuedRequests = MutableStateFlow<List<Request>>(emptyList())
    val queuedRequests: StateFlow<List<Request>> = _queuedRequests.asStateFlow()

    private val _auditLog = MutableStateFlow<List<AuditReceipt>>(emptyList())
    val auditLog: StateFlow<List<AuditReceipt>> = _auditLog.asStateFlow()

    private val _uiShown = MutableStateFlow(false)
    /** True while at least one app screen is visible, so the in-app dialog can show. */
    val uiShown: StateFlow<Boolean> = _uiShown.asStateFlow()

    fun uiVisible(visible: Boolean) {
        if (visible) {
            visibleScreens.incrementAndGet()
            _uiShown.value = true
        } else {
            _uiShown.value = visibleScreens.updateAndGet { maxOf(0, it - 1) } > 0
        }
    }

    /**
     * The assistant service can show a confirmation notification and route its Allow/Deny actions
     * back to [answer]. Without this surface, a request with no visible app screen still gets NO_UI.
     */
    fun setExternalConfirmationAvailable(available: Boolean) {
        externalConfirmationsAvailable.set(available)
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
     * - single-use approvals bound to [tool] + [arguments] (or [summary] when there are none)
     * - deduplication of identical calls onto one open prompt
     * - decoupled short RPC wait ([rpcWaitMs]) vs. persistent queued approval state ([approvalTtlMs])
     *
     * Pass [arguments] exactly as the tool will run them, so an approval cannot carry over to a call
     * whose arguments differ but whose summary reads the same.
     */
    suspend fun confirmWithOutcome(
        tool: String,
        summary: String,
        sessionId: String = "default",
        preApproved: Boolean = false,
        rpcWaitMs: Long = rpcTimeoutMs,
        arguments: Map<String, String?>? = null,
        heading: String? = null,
        targetLabel: String? = null,
        argumentsText: String? = null,
    ): ConfirmationOutcome {
        val now = clock()
        pruneExpired(now)
        val normSession = sessionId.ifBlank { "default" }
        val summaryHash = sha256_12(summary)
        val callKey = ToolCallApprovals.callKey(normSession, tool, arguments, summary)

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

        // 2. An approval the user gave after the asking call returned PENDING_QUEUED: used up here
        if (approvals.consume(callKey, now)) {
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
        }

        // 3. Non-interactive UI check (unless a matching request is already queued or a notification surface exists)
        val existing = inflightByKey[callKey]
        if (existing == null && visibleScreens.get() == 0 && !externalConfirmationsAvailable.get()) {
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

        // 4. Identical call (same locally computed key): share the open prompt if there is one
        val req = existing ?: run {
            val created = Request(
                id = ids.incrementAndGet(),
                tool = tool,
                summary = summary,
                sessionId = normSession,
                callKey = callKey,
                summarySha256_12 = summaryHash,
                createdAtMs = now,
                heading = heading,
                targetLabel = targetLabel,
                argumentsText = argumentsText,
            )
            // Insert under the answer lock so a supersede/clear cannot race this insert.
            synchronized(answerLock) {
                val current = inflightByKey[callKey]
                if (current != null) {
                    current
                } else {
                    inflightByKey[callKey] = created
                    queued[created.id] = created
                    syncPendingStates()
                    created
                }
            }
        }

        // 5. Decoupled short synchronous RPC wait: do NOT cancel/clear [req] on timeout
        val decision = if (rpcWaitMs <= 0L) {
            if (req.answer.isCompleted) withTimeoutOrNull(1L) { req.answer.await() } else null
        } else {
            withTimeoutOrNull(rpcWaitMs) { req.answer.await() }
        }

        return when (decision) {
            // The tap went to an identical call that took the approval first: ask again for this one.
            true -> if (!approvals.consume(callKey, clock())) {
                confirmWithOutcome(
                    tool, summary, normSession, preApproved = false, rpcWaitMs = rpcWaitMs, arguments = arguments,
                    heading = heading, targetLabel = targetLabel, argumentsText = argumentsText,
                )
            } else {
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

    /**
     * The user's answer to request [id]. Grants at most once per request: a second call for the same
     * request (a double tap, or a call from another thread) finds it already answered and does nothing,
     * so it cannot leave a spare approval for the next identical call. A denial also revokes any live
     * approval for the same call content.
     */
    fun answer(id: Long, allow: Boolean) {
        synchronized(answerLock) {
            val req = queued.remove(id) ?: _pending.value?.takeIf { it.id == id }
            // Claim the request before anything else (the grant reads the clock), so neither a second
            // thread nor a re-entrant call can grant for it again.
            if (req != null && !req.answer.isCompleted && req.answered.compareAndSet(false, true)) {
                inflightByKey.remove(req.callKey, req)
                // One approval for this call's exact content; the waiting call (or the next identical one) uses it up.
                if (allow) {
                    val now = clock()
                    sweepRecentCallKeys(now)
                    val generation = nextGrantGeneration.incrementAndGet()
                    grantGenerationByKey[req.callKey] = generation
                    approvals.grant(req.callKey, req.sessionId, now)
                    recentCallKeys[req.id] = RecentLink(req.callKey, generation, req.sessionId, now)
                } else {
                    approvals.revoke(req.callKey)
                    grantGenerationByKey.remove(req.callKey)
                }
                req.answer.complete(allow)
            }
            syncPendingStates()
        }
    }

    /**
     * Marks a queued request as superseded: a run that was waiting for the user's tap has finished,
     * so a late Allow (or Deny) for it does nothing and grants nothing. Revokes any live approval,
     * including one granted just before this call by an answer that already removed the request.
     */
    fun supersede(id: Long?, sessionId: String? = null) {
        synchronized(answerLock) {
            val now = clock()
            sweepRecentCallKeys(now)
            val normSession = sessionId?.takeIf { it.isNotBlank() }
            if (id == null) {
                // Scope the clear to one session when it is known; with no session, clear everything.
                val toCancel = if (normSession == null) {
                    queued.values.toList()
                } else {
                    queued.values.filter { it.sessionId == normSession }
                }
                for (req in toCancel) {
                    queued.remove(req.id)
                    inflightByKey.remove(req.callKey, req)
                    approvals.revoke(req.callKey)
                    grantGenerationByKey.remove(req.callKey)
                    req.answered.set(true)
                    if (!req.answer.isCompleted) req.answer.complete(false)
                }
                val linksToRevoke = recentCallKeys.filterValues { link ->
                    normSession == null || link.sessionId == normSession
                }
                for ((linkId, link) in linksToRevoke) {
                    // Revoke only the exact grant generation this link points at.
                    if (grantGenerationByKey[link.callKey] == link.generation) {
                        approvals.revoke(link.callKey)
                        grantGenerationByKey.remove(link.callKey)
                    }
                    recentCallKeys.remove(linkId)
                }
                syncPendingStates()
                return
            }
            val req = queued.remove(id) ?: _pending.value?.takeIf { it.id == id }
            if (req != null) {
                inflightByKey.remove(req.callKey, req)
                approvals.revoke(req.callKey)
                grantGenerationByKey.remove(req.callKey)
                req.answered.set(true)
                if (!req.answer.isCompleted) req.answer.complete(false)
            } else {
                recentCallKeys.remove(id)?.let { link ->
                    if (grantGenerationByKey[link.callKey] == link.generation) {
                        approvals.revoke(link.callKey)
                        grantGenerationByKey.remove(link.callKey)
                    }
                }
            }
            syncPendingStates()
        }
    }

    fun invalidateSession(sessionId: String) {
        val normSession = sessionId.ifBlank { "default" }
        synchronized(answerLock) {
            approvals.revokeSession(normSession)
            val toCancel = queued.values.filter { it.sessionId == normSession }
            for (req in toCancel) {
                queued.remove(req.id)
                inflightByKey.remove(req.callKey, req)
                req.answer.complete(false)
            }
            syncPendingStates()
        }
    }

    private fun pruneExpired(now: Long) {
        approvals.pruneExpired(now)
        synchronized(answerLock) {
            sweepRecentCallKeys(now)
            val expired = queued.values.filter { now - it.createdAtMs > approvalTtlMs }
            if (expired.isNotEmpty()) {
                for (req in expired) {
                    queued.remove(req.id)
                    inflightByKey.remove(req.callKey, req)
                    req.answer.complete(false)
                }
                syncPendingStates()
            }
        }
    }

    private fun syncPendingStates() {
        val ordered = queued.values.sortedBy { it.id }
        _queuedRequests.value = ordered
        _pending.value = ordered.firstOrNull()
    }

    private fun sweepRecentCallKeys(now: Long) {
        val entries = recentCallKeys.entries.iterator()
        while (entries.hasNext()) {
            val (id, link) = entries.next()
            if (now - link.timestampMs > approvalTtlMs) {
                // The grant has lapsed with its link; drop the generation too so distinct
                // approved calls do not grow this map for the life of the process.
                if (grantGenerationByKey[link.callKey] == link.generation) {
                    grantGenerationByKey.remove(link.callKey)
                }
                entries.remove()
            }
        }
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

        fun sha256_12(input: String): String = Hashing.sha256x12(input)
    }
}
