package dev.lattice.edge.context

/**
 * A Secretary reply sent without the user's tap always says it is automated (the user is away and the other person
 * must not think they wrote it). A reply the user approved goes out as written.
 */
object SecretaryReplyFormatter {
    const val DISCLOSURE_PREFIX = "[Auto-reply] "
    private val EXISTING = Regex("""^\s*(\[auto[- ]?reply]|\[automated]|auto[- ]?reply:)""", RegexOption.IGNORE_CASE)

    fun formatForSend(draft: String, autonomous: Boolean, maxChars: Int = 500): String {
        val cleaned = draft.trim()
        if (cleaned.isEmpty()) return ""
        if (!autonomous) return cleaned.take(maxChars)
        val body = if (EXISTING.containsMatchIn(cleaned)) cleaned else DISCLOSURE_PREFIX + cleaned
        return body.take(maxChars)
    }
}

/**
 * One reply slot per thread per [cooldownMs], claimed before the model runs, so two notification updates for the
 * same thread can't both draft and send. [release] gives the slot back when nothing was sent.
 */
class ReplyCooldownGate(private val cooldownMs: Long = 15_000L, private val maxTrackedKeys: Int = 256) {
    private val lock = Any()
    private val until = LinkedHashMap<String, Long>(32, 0.75f, true)

    fun tryAcquire(threadKey: String, nowElapsedMs: Long): Boolean = synchronized(lock) {
        val blocked = until[threadKey]
        if (blocked != null && nowElapsedMs < blocked) return false
        until[threadKey] = nowElapsedMs + cooldownMs
        while (until.size > maxTrackedKeys) { val k = until.keys.firstOrNull() ?: break; until.remove(k) }
        true
    }

    fun release(threadKey: String): Unit = synchronized(lock) { until.remove(threadKey) }
}

/** How the Secretary loop delivers a drafted reply. REQUIRE_USER_TAP is the default: nothing goes out until the user taps Send. */
enum class SecretaryDeliveryMode { OFF, REQUIRE_USER_TAP, AUTONOMOUS_DISCLOSED }

/** Explicit policy verdict for [CoreGatePolicy] so callers never exit silently without a reason. */
enum class GateDecision(val allowed: Boolean, val reason: String) {
    ALLOWED(true, "allowed"),
    BLANK_PACKAGE(false, "blank package name"),
    OWN_APP(false, "own package ignored"),
    NOT_ALLOWLISTED(false, "app not enabled in Secretary allowlist"),
}

/**
 * Explicit allowlist gate before the Secretary drafts or sends.
 * Safe default: fails closed for unknown apps while allowing packages explicitly enabled by the user.
 * Autonomous sends always carry the "[Auto-reply] " prefix ([SecretaryReplyFormatter]).
 */
object CoreGatePolicy {
    private val lock = Any()
    private val enabledPackages = LinkedHashSet<String>()

    fun enablePackage(packageName: String): Unit = synchronized(lock) {
        val clean = packageName.trim()
        if (clean.isNotEmpty()) enabledPackages.add(clean)
    }

    fun disablePackage(packageName: String): Unit = synchronized(lock) {
        enabledPackages.remove(packageName.trim())
    }

    fun setEnabledPackages(packages: Collection<String>): Unit = synchronized(lock) {
        enabledPackages.clear()
        packages.map { it.trim() }.filter { it.isNotEmpty() }.forEach { enabledPackages.add(it) }
    }

    fun clearEnabledPackages(): Unit = synchronized(lock) {
        enabledPackages.clear()
    }

    fun enabledPackages(): Set<String> = synchronized(lock) { enabledPackages.toSet() }

    fun evaluate(packageName: String, ownPackage: String): GateDecision = synchronized(lock) {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return GateDecision.BLANK_PACKAGE
        if (pkg == ownPackage.trim()) return GateDecision.OWN_APP
        return if (enabledPackages.contains(pkg)) GateDecision.ALLOWED else GateDecision.NOT_ALLOWLISTED
    }

    fun allows(packageName: String, ownPackage: String): Boolean = evaluate(packageName, ownPackage).allowed
}

/**
 * Access-ordered bounded cache that refuses to evict the currently protected (active) key.
 * Used for inline notification reply handles so active 1-tap drafts never lose their PendingIntent.
 */
class BoundedReplyCache<V : Any>(
    private val maxEntries: Int = 64,
    private val protectedKeyProvider: () -> String? = { null },
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, V>(16, 0.75f, true)

    fun put(key: String, value: V): Unit = synchronized(lock) {
        entries[key] = value
        val protectedKey = protectedKeyProvider()
        while (entries.size > maxEntries) {
            val evictKey = entries.keys.firstOrNull { it != protectedKey } ?: break
            entries.remove(evictKey)
        }
    }

    fun get(key: String): V? = synchronized(lock) { entries[key] }

    fun remove(key: String): V? = synchronized(lock) { entries.remove(key) }

    fun size(): Int = synchronized(lock) { entries.size }

    fun containsKey(key: String): Boolean = synchronized(lock) { entries.containsKey(key) }

    fun clear(): Unit = synchronized(lock) { entries.clear() }
}

/** Pure-Kotlin outcome of handling a Judge Digest notification action (Send / Defer / Skip / Swipe-Dismiss). */
data class JudgeActionOutcome(
    val sent: Boolean,
    val acknowledged: Boolean,
    val deferred: Boolean,
    val digest: JudgeDigest,
    val failureNotice: String? = null,
)

/**
 * Coordinates Judge Digest notification actions against [JudgeAgentRollupScheduler] without Android dependencies.
 * Guarantees M1 (never acknowledge when `send` returns false) and M2 (clean Defer / Skip / Swipe-Dismiss transitions).
 */
object JudgeActionCoordinator {
    const val DEFAULT_DEFER_MS: Long = 2 * 60 * 60_000L
    const val SWIPE_DISMISS_DEFER_MS: Long = 15 * 60_000L

    fun onSendAttempt(
        scheduler: JudgeAgentRollupScheduler,
        key: String,
        sendSucceeded: Boolean,
        nowMs: Long,
        judgeWindowOpen: Boolean = true,
    ): JudgeActionOutcome {
        return if (sendSucceeded) {
            val next = scheduler.acknowledge(key, nowMs, judgeWindowOpen)
            JudgeActionOutcome(sent = true, acknowledged = true, deferred = false, digest = next)
        } else {
            val kept = scheduler.snapshot(nowMs, judgeWindowOpen)
            JudgeActionOutcome(
                sent = false,
                acknowledged = false,
                deferred = false,
                digest = kept,
                failureNotice = "Reply didn't go out — the chat app cancelled or dropped the reply action. Item kept active.",
            )
        }
    }

    fun onDefer(
        scheduler: JudgeAgentRollupScheduler,
        key: String,
        nowMs: Long,
        deferMs: Long = DEFAULT_DEFER_MS,
        judgeWindowOpen: Boolean = true,
    ): JudgeActionOutcome {
        val next = scheduler.defer(key, nowMs, deferMs, judgeWindowOpen)
        return JudgeActionOutcome(sent = false, acknowledged = false, deferred = true, digest = next)
    }

    fun onSkip(
        scheduler: JudgeAgentRollupScheduler,
        key: String,
        nowMs: Long,
        judgeWindowOpen: Boolean = true,
    ): JudgeActionOutcome {
        val next = scheduler.acknowledge(key, nowMs, judgeWindowOpen)
        return JudgeActionOutcome(sent = false, acknowledged = true, deferred = false, digest = next)
    }

    fun onSwipeDismiss(
        scheduler: JudgeAgentRollupScheduler,
        key: String,
        nowMs: Long,
        judgeWindowOpen: Boolean = true,
    ): JudgeActionOutcome = onDefer(scheduler, key, nowMs, SWIPE_DISMISS_DEFER_MS, judgeWindowOpen)
}

/** A MessagingStyle message is the user's own when it has no person, or its person matches the style's user by key, else by name. */
object SelfSender {
    fun isSelf(personPresent: Boolean, personKey: String?, personName: String?, userKey: String?, userName: String?): Boolean {
        if (!personPresent) return true
        if (!personKey.isNullOrBlank() && !userKey.isNullOrBlank()) return personKey == userKey
        return !personName.isNullOrBlank() && !userName.isNullOrBlank() && personName == userName
    }
}

/**
 * Critical-path priority tiers for the Judge Agent Rollup scheduler.
 * Lower [priorityRank] means higher urgency on the critical path:
 * NEEDS_JUDGE > BLOCKED > STALLED > MOVING > QUIET.
 */
enum class AgentLaneState(val priorityRank: Int, val label: String) {
    NEEDS_JUDGE(0, "NEEDS_JUDGE"),
    BLOCKED(1, "BLOCKED"),
    STALLED(2, "STALLED"),
    MOVING(3, "MOVING"),
    QUIET(4, "QUIET"),
}

/** Severity / blast-radius tier within a lane so P0 blockers always outrank cosmetic asks. */
enum class JudgeSeverity(val rank: Int, val label: String) {
    P0_BLOCKER(0, "P0"),
    P1_SHIP(1, "P1"),
    P2_REVIEW(2, "P2"),
    P3_INFO(3, "P3"),
}

/**
 * Explicit 3-tier operating mode hierarchy for multi-agent oversight:
 * - [SECRETARY]: filter noise, enforce allowlist/batch window, surface only judge-worthy items (safe default).
 * - [ADVOCATE]: rank critical-path blockers and attach a concrete recommended action, rationale, and trade-off.
 * - [AUTOPOETIC]: bounded self-correction for safe reversible stalled loops with a hard retry cap + circuit breaker
 *   that escalates back to [SECRETARY]/Judge when exhausted or when any policy/approval gate is hit.
 */
enum class JudgeAgentMode(val label: String) {
    SECRETARY("Secretary"),
    ADVOCATE("Advocate"),
    AUTOPOETIC("Autopoetic");

    fun next(): JudgeAgentMode = when (this) {
        SECRETARY -> ADVOCATE
        ADVOCATE -> AUTOPOETIC
        AUTOPOETIC -> SECRETARY
    }
}

/** Concrete recommendation payload attached to [JudgeDecisionItem] in [JudgeAgentMode.ADVOCATE] mode. */
data class JudgeRecommendation(
    val action: String,
    val rationale: String,
    val tradeOff: String,
)

/** Receipt returned by [JudgeAgentRollupScheduler.attemptAutopoeticRecovery]. */
data class AutopoeticOutcome(
    val handledInternally: Boolean,
    val retryCount: Int,
    val maxRetries: Int,
    val escalatedToJudge: Boolean,
    val effectiveModeAfter: JudgeAgentMode,
    val reason: String,
    val digest: JudgeDigest,
)

/** Latest deduplicated state of one agent/source tracked by [JudgeAgentRollupScheduler]. */
data class AgentPulse(
    val agentId: String,
    val displayName: String,
    val summary: String,
    val state: AgentLaneState,
    val lastMovementAtMs: Long,
    val lastUpdateAtMs: Long,
    val needsJudgeAction: Boolean = false,
    val actionKey: String? = null,
    val actionText: String? = null,
    val actionPkg: String? = null,
    val burstCount: Int = 1,
    val severity: JudgeSeverity = JudgeSeverity.P2_REVIEW,
    val downstreamBlockedCount: Int = 0,
    val progressToken: String? = null,
    val deferredUntilMs: Long = 0L,
)

/** Single actionable decision surfaced to the judge (at most one active at a time). */
data class JudgeDecisionItem(
    val agentId: String,
    val displayName: String,
    val summary: String,
    val effectiveState: AgentLaneState,
    val actionKey: String?,
    val actionText: String?,
    val actionPkg: String?,
    val lastMovementAtMs: Long,
    val staleForMs: Long,
    val burstCount: Int,
    val severity: JudgeSeverity = JudgeSeverity.P2_REVIEW,
    val downstreamBlockedCount: Int = 0,
    val recommendation: JudgeRecommendation? = null,
)

/** Per-agent row inside [JudgeDigest], ordered on the critical path. */
data class AgentRollupEntry(
    val agentId: String,
    val displayName: String,
    val summary: String,
    val effectiveState: AgentLaneState,
    val lastMovementAtMs: Long,
    val lastUpdateAtMs: Long,
    val staleForMs: Long,
    val burstCount: Int,
    val isActiveDecision: Boolean,
    val severity: JudgeSeverity = JudgeSeverity.P2_REVIEW,
    val downstreamBlockedCount: Int = 0,
    val isDeferred: Boolean = false,
)

/**
 * Single rolled-up Judge Digest collapsing concurrent bursts from 5-6+ agents into:
 * - at most 1 [activeDecision] on the critical path (with P0 preemption over lower tiers),
 * - a prioritized waiting queue of remaining critical-path items (`NEEDS_JUDGE`, `BLOCKED`, `STALLED`),
 * - background noise counts (`MOVING`, `QUIET`) queued off the judge's active focus.
 */
data class JudgeDigest(
    val generatedAtMs: Long,
    val totalAgents: Int,
    val needsJudgeCount: Int,
    val blockedCount: Int,
    val stalledCount: Int,
    val movingCount: Int,
    val quietCount: Int,
    val deduplicatedPings: Int,
    val activeDecision: JudgeDecisionItem?,
    val waitingQueueCount: Int,
    val waitingQueueSummary: List<String>,
    val backgroundQueueCount: Int,
    val entries: List<AgentRollupEntry>,
    val headline: String,
    val preemptedPreviousAgentId: String? = null,
    val deferredCount: Int = 0,
    val mode: JudgeAgentMode = JudgeAgentMode.SECRETARY,
    val autopoeticRetriesUsed: Int = 0,
)

/**
 * Pure-Kotlin critical-path priority scheduler & attention throttle for the judge role.
 *
 * Hardened against red-team failure modes:
 * - **Preemption:** `P0_BLOCKER` preempts a lower-tier pinned decision; equal/lower tiers never thrash mid-read.
 * - **Goodhart-resistant stall detection:** When a `progressToken` (receipt/milestone hash) is present,
 *   changing summary text alone does NOT advance `lastMovementAtMs`.
 * - **Blast-radius ordering:** `severity` -> `downstreamBlockedCount` (desc) -> `lastMovementAtMs` (asc)
 *   -> `burstCount` (desc) -> `agentId` (asc).
 * - **Critical-path preserving eviction:** Evicts `QUIET`, then `MOVING`, before ever touching critical-path lanes.
 * - **Batch windows & defer:** When `judgeWindowOpen == false`, only `P0_BLOCKER` breaks through immediately.
 */
class JudgeAgentRollupScheduler(
    private val stallThresholdMs: Long = 10 * 60_000L,
    private val maxTrackedAgents: Int = 64,
    private val maxWaitingSummaries: Int = 8,
    private val maxSelfCorrectRetries: Int = 2,
) {
    private val lock = Any()
    private val pulses = LinkedHashMap<String, AgentPulse>(16, 0.75f, true)
    private val selfCorrectRetries = HashMap<String, Int>()
    private var activeAgentId: String? = null
    private var totalIngestedPings: Int = 0
    @Volatile private var mode: JudgeAgentMode = JudgeAgentMode.SECRETARY

    fun currentMode(): JudgeAgentMode = mode

    fun setMode(newMode: JudgeAgentMode): JudgeAgentMode = synchronized(lock) {
        mode = newMode
        mode
    }

    fun cycleMode(): JudgeAgentMode = synchronized(lock) {
        mode = mode.next()
        mode
    }

    /**
     * Bounded self-correction for [JudgeAgentMode.AUTOPOETIC] mode.
     * - Only auto-defers/retries safe, reversible loops when no policy/approval gate is hit.
     * - When retries are exhausted or a gate is hit, the circuit breaker trips back to [JudgeAgentMode.SECRETARY]
     *   and escalates the item to the Judge (`NEEDS_JUDGE`). Never bypasses hard gates or fires external writes.
     */
    fun attemptAutopoeticRecovery(
        agentId: String,
        nowMs: Long,
        isReversibleLoop: Boolean,
        policyGateHit: Boolean = false,
        deferMs: Long = 10 * 60_000L,
        judgeWindowOpen: Boolean = true,
    ): AutopoeticOutcome = synchronized(lock) {
        val prev = pulses[agentId]
            ?: return@synchronized AutopoeticOutcome(
                handledInternally = false,
                retryCount = 0,
                maxRetries = maxSelfCorrectRetries,
                escalatedToJudge = false,
                effectiveModeAfter = mode,
                reason = "unknown agent",
                digest = buildDigestLocked(nowMs, judgeWindowOpen),
            )

        if (mode != JudgeAgentMode.AUTOPOETIC) {
            return@synchronized AutopoeticOutcome(
                handledInternally = false,
                retryCount = selfCorrectRetries[agentId] ?: 0,
                maxRetries = maxSelfCorrectRetries,
                escalatedToJudge = true,
                effectiveModeAfter = mode,
                reason = "mode is ${mode.label}; manual judge review required",
                digest = buildDigestLocked(nowMs, judgeWindowOpen),
            )
        }

        if (policyGateHit || !isReversibleLoop) {
            mode = JudgeAgentMode.SECRETARY
            val escalatedSeverity = if (prev.severity == JudgeSeverity.P0_BLOCKER) JudgeSeverity.P0_BLOCKER else JudgeSeverity.P1_SHIP
            pulses[agentId] = prev.copy(
                state = AgentLaneState.NEEDS_JUDGE,
                needsJudgeAction = true,
                severity = escalatedSeverity,
                deferredUntilMs = 0L,
                lastUpdateAtMs = maxOf(prev.lastUpdateAtMs, nowMs),
            )
            return@synchronized AutopoeticOutcome(
                handledInternally = false,
                retryCount = selfCorrectRetries[agentId] ?: 0,
                maxRetries = maxSelfCorrectRetries,
                escalatedToJudge = true,
                effectiveModeAfter = mode,
                reason = if (policyGateHit) "policy gate hit — circuit breaker escalated to Secretary" else "non-reversible action — escalated to Secretary",
                digest = buildDigestLocked(nowMs, judgeWindowOpen),
            )
        }

        val used = selfCorrectRetries[agentId] ?: 0
        if (used >= maxSelfCorrectRetries) {
            mode = JudgeAgentMode.SECRETARY
            val escalatedSeverity = if (prev.severity == JudgeSeverity.P0_BLOCKER) JudgeSeverity.P0_BLOCKER else JudgeSeverity.P1_SHIP
            pulses[agentId] = prev.copy(
                state = AgentLaneState.NEEDS_JUDGE,
                needsJudgeAction = true,
                severity = escalatedSeverity,
                deferredUntilMs = 0L,
                lastUpdateAtMs = maxOf(prev.lastUpdateAtMs, nowMs),
            )
            return@synchronized AutopoeticOutcome(
                handledInternally = false,
                retryCount = used,
                maxRetries = maxSelfCorrectRetries,
                escalatedToJudge = true,
                effectiveModeAfter = mode,
                reason = "retry cap ($maxSelfCorrectRetries) exhausted — circuit breaker escalated to Secretary",
                digest = buildDigestLocked(nowMs, judgeWindowOpen),
            )
        }

        val nextCount = used + 1
        selfCorrectRetries[agentId] = nextCount
        pulses[agentId] = prev.copy(
            deferredUntilMs = nowMs + maxOf(0L, deferMs),
            lastUpdateAtMs = maxOf(prev.lastUpdateAtMs, nowMs),
        )
        if (activeAgentId == agentId) activeAgentId = null
        AutopoeticOutcome(
            handledInternally = true,
            retryCount = nextCount,
            maxRetries = maxSelfCorrectRetries,
            escalatedToJudge = false,
            effectiveModeAfter = mode,
            reason = "auto-deferred safe reversible loop (attempt $nextCount/$maxSelfCorrectRetries)",
            digest = buildDigestLocked(nowMs, judgeWindowOpen),
        )
    }

    fun recordUpdate(
        agentId: String,
        displayName: String,
        summary: String,
        nowMs: Long,
        reportedState: AgentLaneState = AgentLaneState.MOVING,
        needsJudgeAction: Boolean = reportedState == AgentLaneState.NEEDS_JUDGE,
        actionKey: String? = null,
        actionText: String? = null,
        actionPkg: String? = null,
        severity: JudgeSeverity = if (needsJudgeAction) JudgeSeverity.P2_REVIEW else JudgeSeverity.P3_INFO,
        downstreamBlockedCount: Int = 0,
        progressToken: String? = null,
        judgeWindowOpen: Boolean = true,
    ): JudgeDigest = synchronized(lock) {
        val cleanId = agentId.trim().ifEmpty { return@synchronized buildDigestLocked(nowMs, judgeWindowOpen) }
        val cleanName = displayName.trim().ifEmpty { cleanId }
        val cleanSummary = summary.trim()
        val prev = pulses[cleanId]
        val normalizedState = if (needsJudgeAction) AgentLaneState.NEEDS_JUDGE else reportedState
        val cleanToken = progressToken?.trim()?.takeIf { it.isNotEmpty() }
        val effectiveToken = cleanToken ?: prev?.progressToken

        val isRealMovement = when {
            prev == null -> true
            prev.state != normalizedState -> true
            prev.needsJudgeAction != needsJudgeAction -> true
            // When a progress token / milestone receipt is tracked, text churn alone NEVER counts as movement.
            prev.progressToken != null || cleanToken != null -> cleanToken != null && cleanToken != prev.progressToken
            !prev.summary.equals(cleanSummary, ignoreCase = true) -> true
            prev.actionText != actionText -> true
            else -> false
        }

        val lastMovement = when {
            prev == null -> nowMs
            isRealMovement -> maxOf(prev.lastMovementAtMs, nowMs)
            else -> prev.lastMovementAtMs
        }
        val lastUpdate = if (prev == null) nowMs else maxOf(prev.lastUpdateAtMs, nowMs)
        val burstCount = (prev?.burstCount ?: 0) + 1
        totalIngestedPings += 1

        pulses[cleanId] = AgentPulse(
            agentId = cleanId,
            displayName = cleanName,
            summary = cleanSummary,
            state = normalizedState,
            lastMovementAtMs = lastMovement,
            lastUpdateAtMs = lastUpdate,
            needsJudgeAction = needsJudgeAction,
            actionKey = actionKey ?: prev?.actionKey,
            actionText = actionText ?: prev?.actionText,
            actionPkg = actionPkg ?: prev?.actionPkg,
            burstCount = burstCount,
            severity = severity,
            downstreamBlockedCount = maxOf(0, downstreamBlockedCount),
            progressToken = effectiveToken,
            deferredUntilMs = if (needsJudgeAction && prev?.needsJudgeAction == false) 0L else (prev?.deferredUntilMs ?: 0L),
        )

        evictIfNeededLocked(nowMs)
        buildDigestLocked(nowMs, judgeWindowOpen)
    }

    /** Snoozes [agentId] for [deferMs] so it leaves the active slot without dropping its state. */
    fun defer(
        agentId: String,
        nowMs: Long,
        deferMs: Long,
        judgeWindowOpen: Boolean = true,
    ): JudgeDigest = synchronized(lock) {
        val prev = pulses[agentId]
        if (prev != null) {
            pulses[agentId] = prev.copy(deferredUntilMs = nowMs + maxOf(0L, deferMs))
        }
        selfCorrectRetries.remove(agentId)
        if (activeAgentId == agentId) activeAgentId = null
        buildDigestLocked(nowMs, judgeWindowOpen)
    }

    /** Marks [agentId] handled/quiet and advances the single-focus queue to the next critical-path item. */
    fun acknowledge(agentId: String, nowMs: Long, judgeWindowOpen: Boolean = true): JudgeDigest = synchronized(lock) {
        val prev = pulses[agentId]
        if (prev != null) {
            pulses[agentId] = prev.copy(
                state = AgentLaneState.QUIET,
                needsJudgeAction = false,
                actionKey = null,
                actionText = null,
                actionPkg = null,
                downstreamBlockedCount = 0,
                deferredUntilMs = 0L,
                lastMovementAtMs = maxOf(prev.lastMovementAtMs, nowMs),
                lastUpdateAtMs = maxOf(prev.lastUpdateAtMs, nowMs),
            )
        }
        if (activeAgentId == agentId) activeAgentId = null
        buildDigestLocked(nowMs, judgeWindowOpen)
    }

    /** Resolves whichever decision is currently pinned as [JudgeDigest.activeDecision] and promotes the next one. */
    fun resolveActiveDecision(nowMs: Long, judgeWindowOpen: Boolean = true): JudgeDigest = synchronized(lock) {
        val currentId = activeAgentId ?: buildDigestLocked(nowMs, judgeWindowOpen).activeDecision?.agentId
        if (currentId != null) {
            val prev = pulses[currentId]
            if (prev != null) {
                pulses[currentId] = prev.copy(
                    state = AgentLaneState.QUIET,
                    needsJudgeAction = false,
                    actionKey = null,
                    actionText = null,
                    actionPkg = null,
                    downstreamBlockedCount = 0,
                    deferredUntilMs = 0L,
                    lastMovementAtMs = maxOf(prev.lastMovementAtMs, nowMs),
                    lastUpdateAtMs = maxOf(prev.lastUpdateAtMs, nowMs),
                )
            }
            selfCorrectRetries.remove(currentId)
            activeAgentId = null
        }
        buildDigestLocked(nowMs, judgeWindowOpen)
    }

    fun snapshot(nowMs: Long, judgeWindowOpen: Boolean = true): JudgeDigest = synchronized(lock) {
        buildDigestLocked(nowMs, judgeWindowOpen)
    }

    fun clear(): Unit = synchronized(lock) {
        pulses.clear()
        selfCorrectRetries.clear()
        activeAgentId = null
        totalIngestedPings = 0
        mode = JudgeAgentMode.SECRETARY
    }

    private fun evictIfNeededLocked(nowMs: Long) {
        while (pulses.size > maxTrackedAgents) {
            val candidateKey = pulses.entries
                .filter { it.key != activeAgentId }
                .minWithOrNull(
                    compareBy<Map.Entry<String, AgentPulse>>(
                        { -effectiveStateOf(it.value, nowMs).priorityRank }, // QUIET (4) evicted first, NEEDS_JUDGE (0) last
                        { it.value.downstreamBlockedCount },                 // zero blast radius evicted before blockers
                        { -it.value.severity.rank },                         // P3 evicted before P0
                        { it.value.lastUpdateAtMs },                         // oldest stale entry first
                    ),
                )?.key ?: break
            pulses.remove(candidateKey)
            if (candidateKey == activeAgentId) activeAgentId = null
        }
    }

    private fun effectiveStateOf(pulse: AgentPulse, nowMs: Long): AgentLaneState {
        if (pulse.needsJudgeAction || pulse.state == AgentLaneState.NEEDS_JUDGE) return AgentLaneState.NEEDS_JUDGE
        if (pulse.state == AgentLaneState.BLOCKED) return AgentLaneState.BLOCKED
        if (pulse.state == AgentLaneState.QUIET) return AgentLaneState.QUIET
        val elapsed = (nowMs - pulse.lastMovementAtMs).coerceAtLeast(0L)
        return if (elapsed >= stallThresholdMs) AgentLaneState.STALLED else AgentLaneState.MOVING
    }

    private fun buildDigestLocked(nowMs: Long, judgeWindowOpen: Boolean): JudgeDigest {
        val evaluated = pulses.values.map { p -> p to effectiveStateOf(p, nowMs) }
            .sortedWith(
                compareBy<Pair<AgentPulse, AgentLaneState>>(
                    { it.second.priorityRank },
                    { it.first.severity.rank },
                    { -it.first.downstreamBlockedCount },
                    { it.first.lastMovementAtMs },
                    { -it.first.burstCount },
                    { it.first.agentId },
                ),
            )

        val eligibleForActive = evaluated.filter { (p, state) ->
            state == AgentLaneState.NEEDS_JUDGE &&
                p.deferredUntilMs <= nowMs &&
                (judgeWindowOpen || p.severity == JudgeSeverity.P0_BLOCKER)
        }

        val previousPinned = activeAgentId?.let { id -> eligibleForActive.firstOrNull { it.first.agentId == id } }
        val topCandidate = eligibleForActive.firstOrNull()

        var preemptedId: String? = null
        val chosen = when {
            previousPinned == null -> topCandidate
            topCandidate != null &&
                topCandidate.first.agentId != previousPinned.first.agentId &&
                topCandidate.first.severity == JudgeSeverity.P0_BLOCKER &&
                previousPinned.first.severity != JudgeSeverity.P0_BLOCKER -> {
                preemptedId = previousPinned.first.agentId
                topCandidate
            }
            else -> previousPinned
        }
        activeAgentId = chosen?.first?.agentId

        val activeDecision = chosen?.let { (p, state) ->
            JudgeDecisionItem(
                agentId = p.agentId,
                displayName = p.displayName,
                summary = p.summary,
                effectiveState = state,
                actionKey = p.actionKey,
                actionText = p.actionText,
                actionPkg = p.actionPkg,
                lastMovementAtMs = p.lastMovementAtMs,
                staleForMs = (nowMs - p.lastMovementAtMs).coerceAtLeast(0L),
                burstCount = p.burstCount,
                severity = p.severity,
                downstreamBlockedCount = p.downstreamBlockedCount,
                recommendation = if (mode == JudgeAgentMode.ADVOCATE || mode == JudgeAgentMode.AUTOPOETIC) {
                    buildRecommendation(p)
                } else {
                    null
                },
            )
        }

        val entries = evaluated.map { (p, state) ->
            AgentRollupEntry(
                agentId = p.agentId,
                displayName = p.displayName,
                summary = p.summary,
                effectiveState = state,
                lastMovementAtMs = p.lastMovementAtMs,
                lastUpdateAtMs = p.lastUpdateAtMs,
                staleForMs = (nowMs - p.lastMovementAtMs).coerceAtLeast(0L),
                burstCount = p.burstCount,
                isActiveDecision = activeDecision?.agentId == p.agentId,
                severity = p.severity,
                downstreamBlockedCount = p.downstreamBlockedCount,
                isDeferred = p.deferredUntilMs > nowMs,
            )
        }

        val needsJudgeCount = evaluated.count { it.second == AgentLaneState.NEEDS_JUDGE }
        val blockedCount = evaluated.count { it.second == AgentLaneState.BLOCKED }
        val stalledCount = evaluated.count { it.second == AgentLaneState.STALLED }
        val movingCount = evaluated.count { it.second == AgentLaneState.MOVING }
        val quietCount = evaluated.count { it.second == AgentLaneState.QUIET }
        val deferredCount = entries.count { it.isDeferred }

        val waitingCritical = entries.filter {
            !it.isActiveDecision && (
                it.effectiveState == AgentLaneState.NEEDS_JUDGE ||
                    it.effectiveState == AgentLaneState.BLOCKED ||
                    it.effectiveState == AgentLaneState.STALLED
                )
        }
        val waitingSummaries = waitingCritical.take(maxWaitingSummaries).map { entry ->
            val statusPhrase = when (entry.effectiveState) {
                AgentLaneState.NEEDS_JUDGE -> "needs your tap"
                AgentLaneState.BLOCKED -> "blocked"
                AgentLaneState.STALLED -> "stuck (no recent progress)"
                AgentLaneState.MOVING -> "in progress"
                AgentLaneState.QUIET -> "quiet"
            }
            val severityPhrase = when (entry.severity) {
                JudgeSeverity.P0_BLOCKER -> "urgent"
                JudgeSeverity.P1_SHIP -> "high priority"
                JudgeSeverity.P2_REVIEW -> ""
                JudgeSeverity.P3_INFO -> "low priority"
            }
            val qualifiers = ArrayList<String>(3)
            if (severityPhrase.isNotEmpty()) qualifiers.add(severityPhrase)
            if (entry.downstreamBlockedCount > 0) {
                qualifiers.add(
                    if (entry.downstreamBlockedCount == 1) "blocks 1 task"
                    else "blocks ${entry.downstreamBlockedCount} tasks",
                )
            }
            if (entry.isDeferred) qualifiers.add("snoozed")
            val suffix = if (qualifiers.isEmpty()) "" else " (${qualifiers.joinToString(", ")})"
            val detail = entry.summary.take(140)
            "${entry.displayName} — $statusPhrase$suffix: $detail"
        }

        val backgroundCount = movingCount + quietCount
        val deduped = (totalIngestedPings - pulses.size).coerceAtLeast(0)

        val parts = ArrayList<String>(5)
        if (activeDecision != null) {
            val sevLabel = if (activeDecision.severity == JudgeSeverity.P0_BLOCKER) "urgent" else "ready"
            parts.add("1 $sevLabel")
        }
        if (preemptedId != null) parts.add("jumped ahead of $preemptedId")
        if (waitingCritical.isNotEmpty()) parts.add("${waitingCritical.size} waiting")
        if (stalledCount > 0) parts.add("$stalledCount stuck")
        if (blockedCount > 0) parts.add("$blockedCount blocked")
        if (movingCount > 0) parts.add("$movingCount active")
        if (quietCount > 0 && parts.isEmpty()) parts.add("$quietCount quiet")
        val headline = if (parts.isEmpty()) "All quiet" else parts.joinToString(" · ")

        return JudgeDigest(
            generatedAtMs = nowMs,
            totalAgents = entries.size,
            needsJudgeCount = needsJudgeCount,
            blockedCount = blockedCount,
            stalledCount = stalledCount,
            movingCount = movingCount,
            quietCount = quietCount,
            deduplicatedPings = deduped,
            activeDecision = activeDecision,
            waitingQueueCount = waitingCritical.size,
            waitingQueueSummary = waitingSummaries,
            backgroundQueueCount = backgroundCount,
            entries = entries,
            headline = headline,
            preemptedPreviousAgentId = preemptedId,
            deferredCount = deferredCount,
            mode = mode,
            autopoeticRetriesUsed = selfCorrectRetries.values.sum(),
        )
    }

    private fun buildRecommendation(p: AgentPulse): JudgeRecommendation {
        val action = when {
            p.severity == JudgeSeverity.P0_BLOCKER -> "Resolve or approve immediately"
            p.downstreamBlockedCount >= 2 -> "Unblock first (${p.downstreamBlockedCount} tasks waiting)"
            !p.actionText.isNullOrBlank() -> "Send drafted reply or defer 2h"
            else -> "Review summary and mark handled"
        }
        val rationale = when {
            p.severity == JudgeSeverity.P0_BLOCKER -> "Marked urgent; holding it back risks stalling active work."
            p.downstreamBlockedCount > 0 -> "Highest blast radius on the queue (${p.downstreamBlockedCount} downstream tasks)."
            else -> "Next highest-priority item once urgent blockers are cleared."
        }
        val tradeOff = when {
            p.severity == JudgeSeverity.P0_BLOCKER -> "Interrupts focus now vs. risking a wider outage or stall."
            else -> "Takes ~10s now vs. batching into your next check-in window."
        }
        return JudgeRecommendation(action = action, rationale = rationale, tradeOff = tradeOff)
    }
}
