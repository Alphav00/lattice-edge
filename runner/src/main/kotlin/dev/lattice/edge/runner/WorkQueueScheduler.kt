package dev.lattice.edge.runner

/** Scheduling priority lane. Lower [rank] dispatches first. */
enum class Lane(val rank: Int) {
    CRITICAL_PATH(0),
    ACTIVE_PR(1),
    BACKGROUND_OPS(2),
    NOISE(3),
}

/** Lifecycle state of a queued work item. */
enum class WorkState {
    QUEUED,
    IN_FLIGHT,
    COMPLETED,
    BLOCKED,
    ELIMINATED,
}

/** A single unit of work managed by [WorkQueueScheduler]. */
data class WorkItem(
    val id: String,
    val title: String,
    val lane: Lane,
    val priority: Int = 0,
    val dependsOn: Set<String> = emptySet(),
    val dedupeKey: String? = null,
    val maxRetries: Int = 2,
    val attempts: Int = 0,
    val coalescedCount: Int = 0,
    val state: WorkState = WorkState.QUEUED,
    val enqueuedAtMs: Long,
    val seq: Long,
    val lastReason: String? = null,
)

/** Attention-safe snapshot returned by [WorkQueueScheduler.rollupDigest]. */
data class RollupDigest(
    val inFlight: List<WorkItem>,
    val nextReady: List<WorkItem>,
    val blocked: List<WorkItem>,
    val eliminated: List<WorkItem>,
    val completedCount: Int,
    val coalescedNoiseCount: Int,
)

/**
 * Pure-JVM critical-path work-queue scheduler with WIP cap enforcement, DAG dependency gating,
 * dedupe coalescing, noise starvation under high-priority load, and retry-cap elimination.
 */
class WorkQueueScheduler(
    private val maxConcurrent: Int = 2,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    init {
        require(maxConcurrent > 0) { "maxConcurrent must be > 0." }
    }

    private val items = LinkedHashMap<String, WorkItem>()
    private var nextSeq = 1L

    @Synchronized
    fun enqueue(
        id: String,
        title: String,
        lane: Lane,
        priority: Int = 0,
        dependsOn: Set<String> = emptySet(),
        dedupeKey: String? = null,
        maxRetries: Int = 2,
        reason: String? = null,
    ): WorkItem {
        val cleanId = id.trim()
        val cleanTitle = title.trim()
        val cleanDedupe = dedupeKey?.trim()?.ifEmpty { null }
        require(cleanId.isNotEmpty()) { "Work item id must not be blank." }
        require(cleanTitle.isNotEmpty()) { "Work item title must not be blank." }
        require(maxRetries >= 0) { "maxRetries must be >= 0." }
        require(cleanId !in dependsOn) { "Work item '$cleanId' cannot depend on itself." }

        if (cleanDedupe != null) {
            val active = items.values.firstOrNull {
                it.dedupeKey == cleanDedupe && (it.state == WorkState.QUEUED || it.state == WorkState.IN_FLIGHT)
            }
            if (active != null) {
                val mergedDeps = active.dependsOn + dependsOn
                require(active.id !in mergedDeps) { "Work item '${active.id}' cannot depend on itself." }
                ensureAcyclic(active.id, mergedDeps)
                val upgradedLane = if (lane.rank < active.lane.rank) lane else active.lane
                val upgradedPriority = maxOf(active.priority, priority)
                val updated = active.copy(
                    lane = upgradedLane,
                    priority = upgradedPriority,
                    dependsOn = mergedDeps,
                    coalescedCount = active.coalescedCount + 1,
                    lastReason = reason ?: active.lastReason,
                )
                items[active.id] = updated
                return updated
            }
        }

        require(cleanId !in items) { "Work item '$cleanId' already exists." }
        ensureAcyclic(cleanId, dependsOn)

        val item = WorkItem(
            id = cleanId,
            title = cleanTitle,
            lane = lane,
            priority = priority,
            dependsOn = dependsOn.toSet(),
            dedupeKey = cleanDedupe,
            maxRetries = maxRetries,
            attempts = 0,
            coalescedCount = 0,
            state = WorkState.QUEUED,
            enqueuedAtMs = clock(),
            seq = nextSeq++,
            lastReason = reason,
        )
        items[cleanId] = item
        return item
    }

    @Synchronized
    fun get(id: String): WorkItem? = items[id]

    @Synchronized
    fun nextDispatchable(): List<WorkItem> {
        val inFlightCount = items.values.count { it.state == WorkState.IN_FLIGHT }
        val slots = maxConcurrent - inFlightCount
        if (slots <= 0) return emptyList()

        val starveNoise = items.values.any {
            (it.lane == Lane.CRITICAL_PATH || it.lane == Lane.ACTIVE_PR) &&
                (it.state == WorkState.QUEUED || it.state == WorkState.IN_FLIGHT)
        }

        return items.values
            .asSequence()
            .filter { it.state == WorkState.QUEUED }
            .filter { !(starveNoise && it.lane == Lane.NOISE) }
            .filter { depsSatisfied(it) }
            .sortedWith(DISPATCH_ORDER)
            .take(slots)
            .toList()
    }

    @Synchronized
    fun markInFlight(id: String): WorkItem {
        val item = requireItem(id)
        check(item.state == WorkState.QUEUED) { "Item '$id' must be QUEUED to start, was ${item.state}." }
        check(depsSatisfied(item)) { "Item '$id' has unsatisfied dependencies: ${item.dependsOn}." }
        val inFlightCount = items.values.count { it.state == WorkState.IN_FLIGHT }
        check(inFlightCount < maxConcurrent) { "WIP cap ($maxConcurrent) reached." }
        val updated = item.copy(state = WorkState.IN_FLIGHT)
        items[id] = updated
        return updated
    }

    @Synchronized
    fun markCompleted(id: String, receipt: String? = null): WorkItem {
        val item = requireItem(id)
        check(item.state == WorkState.IN_FLIGHT || item.state == WorkState.QUEUED) {
            "Item '$id' cannot complete from state ${item.state}."
        }
        val updated = item.copy(
            state = WorkState.COMPLETED,
            lastReason = receipt ?: item.lastReason,
        )
        items[id] = updated
        return updated
    }

    @Synchronized
    fun recordFailure(id: String, reason: String, blocking: Boolean = false): WorkItem {
        val item = requireItem(id)
        check(item.state == WorkState.IN_FLIGHT || item.state == WorkState.QUEUED || item.state == WorkState.BLOCKED) {
            "Item '$id' cannot fail from state ${item.state}."
        }
        val attempts = item.attempts + 1
        val nextState = when {
            attempts >= item.maxRetries -> WorkState.ELIMINATED
            blocking -> WorkState.BLOCKED
            else -> WorkState.QUEUED
        }
        val updated = item.copy(
            attempts = attempts,
            state = nextState,
            lastReason = reason,
        )
        items[id] = updated
        return updated
    }

    @Synchronized
    fun rollupDigest(): RollupDigest {
        val inFlight = items.values.filter { it.state == WorkState.IN_FLIGHT }.sortedWith(DISPATCH_ORDER)
        val nextReady = nextDispatchable()
        val blocked = items.values.filter { it.state == WorkState.BLOCKED }.sortedWith(DISPATCH_ORDER)
        val eliminated = items.values.filter { it.state == WorkState.ELIMINATED }.sortedWith(DISPATCH_ORDER)
        val completedCount = items.values.count { it.state == WorkState.COMPLETED }
        val coalescedNoiseCount = items.values
            .filter { it.lane == Lane.NOISE || it.coalescedCount > 0 }
            .sumOf { it.coalescedCount }
        return RollupDigest(
            inFlight = inFlight,
            nextReady = nextReady,
            blocked = blocked,
            eliminated = eliminated,
            completedCount = completedCount,
            coalescedNoiseCount = coalescedNoiseCount,
        )
    }

    @Synchronized
    fun formatRollup(maxNoiseSummary: Int = 3): String {
        val d = rollupDigest()
        val lines = buildList {
            add("WORK_QUEUE in_flight=${d.inFlight.size}/$maxConcurrent ready=${d.nextReady.size} blocked=${d.blocked.size} eliminated=${d.eliminated.size} completed=${d.completedCount} coalesced=${d.coalescedNoiseCount}")
            if (d.inFlight.isNotEmpty()) {
                add("IN_FLIGHT: " + d.inFlight.joinToString(", ") { "${it.id}(${it.lane.name})" })
            }
            if (d.nextReady.isNotEmpty()) {
                add("NEXT_READY: " + d.nextReady.joinToString(", ") { "${it.id}(${it.lane.name})" })
            }
            if (d.blocked.isNotEmpty()) {
                add("BLOCKED: " + d.blocked.take(maxNoiseSummary).joinToString(", ") { it.id })
            }
            if (d.eliminated.isNotEmpty()) {
                add("ELIMINATED: " + d.eliminated.take(maxNoiseSummary).joinToString(", ") { "${it.id}(${it.attempts}/${it.maxRetries})" })
            }
        }
        return lines.joinToString("\n")
    }

    private fun requireItem(id: String): WorkItem =
        items[id] ?: throw NoSuchElementException("Unknown work item '$id'.")

    private fun depsSatisfied(item: WorkItem): Boolean =
        item.dependsOn.all { depId -> items[depId]?.state == WorkState.COMPLETED }

    private fun ensureAcyclic(candidateId: String, candidateDeps: Set<String>) {
        // DFS from each dependency to verify candidateId is not reachable (which would close a cycle).
        val visited = HashSet<String>()
        fun visitsCandidate(nodeId: String): Boolean {
            if (nodeId == candidateId) return true
            if (!visited.add(nodeId)) return false
            val deps = items[nodeId]?.dependsOn ?: return false
            return deps.any { visitsCandidate(it) }
        }
        for (dep in candidateDeps) {
            if (visitsCandidate(dep)) {
                throw IllegalArgumentException("Dependency cycle detected involving '$candidateId' and '$dep'.")
            }
        }
    }

    private companion object {
        val DISPATCH_ORDER: Comparator<WorkItem> = compareBy(
            { it.lane.rank },
            { -it.priority },
            { it.seq },
        )
    }
}
