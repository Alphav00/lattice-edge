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

/**
 * Gate before the Secretary drafts or sends. It fails closed for every app: the screen-rules-off lab build is gone.
 * Autonomous sends always carry the "[Auto-reply] " prefix ([SecretaryReplyFormatter]).
 */
object CoreGatePolicy {
    fun allows(packageName: String, ownPackage: String): Boolean = false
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
)

/**
 * Single rolled-up Judge Digest collapsing concurrent bursts from 5-6+ agents into:
 * - at most 1 [activeDecision] on the critical path,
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
)

/**
 * Pure-Kotlin critical-path priority scheduler & attention throttle for the judge role.
 *
 * - Deduplicates repeated/burst pings per agentId (keeping the latest state and counting collapsed pings).
 * - Identical repeated summaries do NOT advance `lastMovementAtMs`, so spammy heartbeats cannot mask a stall.
 * - Promotes `MOVING` agents to `STALLED` once `nowMs - lastMovementAtMs >= stallThresholdMs`.
 * - Prioritizes deterministically: `NEEDS_JUDGE` > `BLOCKED` > `STALLED` > `MOVING` > `QUIET`,
 *   then oldest `lastMovementAtMs` (anti-starvation), then highest `burstCount`, then `agentId`.
 * - Surfaces at most 1 `activeDecision` at a time and holds the rest calmly in the waiting queue.
 */
class JudgeAgentRollupScheduler(
    private val stallThresholdMs: Long = 10 * 60_000L,
    private val maxTrackedAgents: Int = 64,
    private val maxWaitingSummaries: Int = 8,
) {
    private val lock = Any()
    private val pulses = LinkedHashMap<String, AgentPulse>(16, 0.75f, true)
    private var activeAgentId: String? = null
    private var totalIngestedPings: Int = 0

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
    ): JudgeDigest = synchronized(lock) {
        val cleanId = agentId.trim().ifEmpty { return@synchronized buildDigestLocked(nowMs) }
        val cleanName = displayName.trim().ifEmpty { cleanId }
        val cleanSummary = summary.trim()
        val prev = pulses[cleanId]
        val normalizedState = if (needsJudgeAction) AgentLaneState.NEEDS_JUDGE else reportedState

        val isRealMovement = when {
            prev == null -> true
            !prev.summary.equals(cleanSummary, ignoreCase = true) -> true
            prev.state != normalizedState -> true
            prev.needsJudgeAction != needsJudgeAction -> true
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
        )

        while (pulses.size > maxTrackedAgents) {
            val evictKey = pulses.keys.firstOrNull { it != activeAgentId } ?: pulses.keys.firstOrNull() ?: break
            pulses.remove(evictKey)
            if (evictKey == activeAgentId) activeAgentId = null
        }

        buildDigestLocked(nowMs)
    }

    /** Marks [agentId] handled/quiet and advances the single-focus queue to the next critical-path item. */
    fun acknowledge(agentId: String, nowMs: Long): JudgeDigest = synchronized(lock) {
        val prev = pulses[agentId]
        if (prev != null) {
            pulses[agentId] = prev.copy(
                state = AgentLaneState.QUIET,
                needsJudgeAction = false,
                actionKey = null,
                actionText = null,
                actionPkg = null,
                lastMovementAtMs = maxOf(prev.lastMovementAtMs, nowMs),
                lastUpdateAtMs = maxOf(prev.lastUpdateAtMs, nowMs),
            )
        }
        if (activeAgentId == agentId) activeAgentId = null
        buildDigestLocked(nowMs)
    }

    /** Resolves whichever decision is currently pinned as [JudgeDigest.activeDecision] and promotes the next one. */
    fun resolveActiveDecision(nowMs: Long): JudgeDigest = synchronized(lock) {
        val currentId = activeAgentId ?: buildDigestLocked(nowMs).activeDecision?.agentId
        if (currentId != null) {
            val prev = pulses[currentId]
            if (prev != null) {
                pulses[currentId] = prev.copy(
                    state = AgentLaneState.QUIET,
                    needsJudgeAction = false,
                    actionKey = null,
                    actionText = null,
                    actionPkg = null,
                    lastMovementAtMs = maxOf(prev.lastMovementAtMs, nowMs),
                    lastUpdateAtMs = maxOf(prev.lastUpdateAtMs, nowMs),
                )
            }
            activeAgentId = null
        }
        buildDigestLocked(nowMs)
    }

    fun snapshot(nowMs: Long): JudgeDigest = synchronized(lock) { buildDigestLocked(nowMs) }

    fun clear(): Unit = synchronized(lock) {
        pulses.clear()
        activeAgentId = null
        totalIngestedPings = 0
    }

    private fun effectiveStateOf(pulse: AgentPulse, nowMs: Long): AgentLaneState {
        if (pulse.needsJudgeAction || pulse.state == AgentLaneState.NEEDS_JUDGE) return AgentLaneState.NEEDS_JUDGE
        if (pulse.state == AgentLaneState.BLOCKED) return AgentLaneState.BLOCKED
        if (pulse.state == AgentLaneState.QUIET) return AgentLaneState.QUIET
        val elapsed = (nowMs - pulse.lastMovementAtMs).coerceAtLeast(0L)
        return if (elapsed >= stallThresholdMs) AgentLaneState.STALLED else AgentLaneState.MOVING
    }

    private fun buildDigestLocked(nowMs: Long): JudgeDigest {
        val evaluated = pulses.values.map { p -> p to effectiveStateOf(p, nowMs) }
            .sortedWith(
                compareBy<Pair<AgentPulse, AgentLaneState>>(
                    { it.second.priorityRank },
                    { it.first.lastMovementAtMs },
                    { -it.first.burstCount },
                    { it.first.agentId },
                ),
            )

        val needsJudgeCandidates = evaluated.filter { it.second == AgentLaneState.NEEDS_JUDGE }
        val pinned = activeAgentId?.let { id -> needsJudgeCandidates.firstOrNull { it.first.agentId == id } }
        val chosen = pinned ?: needsJudgeCandidates.firstOrNull()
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
            )
        }

        val needsJudgeCount = evaluated.count { it.second == AgentLaneState.NEEDS_JUDGE }
        val blockedCount = evaluated.count { it.second == AgentLaneState.BLOCKED }
        val stalledCount = evaluated.count { it.second == AgentLaneState.STALLED }
        val movingCount = evaluated.count { it.second == AgentLaneState.MOVING }
        val quietCount = evaluated.count { it.second == AgentLaneState.QUIET }

        val waitingCritical = entries.filter {
            !it.isActiveDecision && (
                it.effectiveState == AgentLaneState.NEEDS_JUDGE ||
                    it.effectiveState == AgentLaneState.BLOCKED ||
                    it.effectiveState == AgentLaneState.STALLED
                )
        }
        val waitingSummaries = waitingCritical.take(maxWaitingSummaries).map { entry ->
            val badge = entry.effectiveState.label
            val detail = entry.summary.take(60)
            "[$badge] ${entry.displayName}: $detail"
        }

        val backgroundCount = movingCount + quietCount
        val deduped = (totalIngestedPings - pulses.size).coerceAtLeast(0)

        val parts = ArrayList<String>(4)
        if (activeDecision != null) parts.add("1 active")
        if (waitingCritical.isNotEmpty()) parts.add("${waitingCritical.size} waiting")
        if (stalledCount > 0) parts.add("$stalledCount stalled")
        if (blockedCount > 0) parts.add("$blockedCount blocked")
        if (movingCount > 0) parts.add("$movingCount moving")
        if (quietCount > 0 && parts.isEmpty()) parts.add("$quietCount quiet")
        val headline = if (parts.isEmpty()) "All quiet" else parts.joinToString(" | ")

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
        )
    }
}
