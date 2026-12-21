package dev.lattice.edge.context

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

/**
 * Phase 2 (Chi 2026-12-19): one in-memory history per (app, conversation) that the notification listener and the
 * accessibility scroll reader both feed. A message seen twice (same side, sender, trimmed text, within
 * [dedupWindowMs]) is kept once. Bounded: [maxMessagesPerThread] per thread, [maxTrackedThreads] threads, least
 * recently used dropped first. Nothing is written to disk.
 */
class ThreadContextStore(
    private val maxMessagesPerThread: Int = ContextEnvelope.DEFAULT_WINDOW * 2,
    private val maxTrackedThreads: Int = 64,
    private val dedupWindowMs: Long = 5_000L,
    private val echoSuppressionTtlMs: Long = 60_000L,
    private val maxCharsPerMessage: Int = 2_000,
) {
    init {
        require(maxMessagesPerThread > 0) { "maxMessagesPerThread must be positive" }
        require(maxTrackedThreads > 0) { "maxTrackedThreads must be positive" }
        require(dedupWindowMs >= 0L && echoSuppressionTtlMs >= 0L) { "windows cannot be negative" }
    }

    private data class OutboundEcho(val text: String, val atMs: Long)
    private val echoes = HashMap<ThreadKey, MutableList<OutboundEcho>>()

    data class ThreadKey(val packageName: String, val threadId: String)

    private val mutex = Mutex()
    private val threads = LinkedHashMap<ThreadKey, ArrayDeque<ThreadMessage>>(32, 0.75f, true)

    /** Merges [incoming]. True when at least one new message from someone else was added (a reply may be due). */
    suspend fun upsertMessages(
        packageName: String,
        threadId: String,
        incoming: List<ThreadMessage>,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = mutex.withLock {
        if (packageName.isBlank() || threadId.isBlank() || incoming.isEmpty()) return@withLock false
        val key = ThreadKey(packageName, threadId)
        pruneEchoes(key, nowMs)
        val echo = echoes[key].orEmpty()
        val buffer = threads.getOrPut(key) { ArrayDeque() }
        var addedInbound = false
        for (c in incoming.sortedBy { it.timestampMs }) {
            val text = norm(c.text)
            if (text.isEmpty()) continue
            // A reply we just sent comes back in the app's updated notification, sometimes under the user's name: it is ours.
            val self = c.isSelf || echo.any { it.text == text }
            val sender = if (self) SELF else c.sender.trim().take(SENDER_MAX)
            val dup = buffer.any { e ->
                e.isSelf == self && (self || e.sender.equals(sender, ignoreCase = true)) && e.text == text &&
                    abs(e.timestampMs - c.timestampMs) <= dedupWindowMs
            }
            if (dup) continue
            append(buffer, c.copy(sender = sender, text = text, isSelf = self))
            if (!self) addedInbound = true
        }
        evict()
        addedInbound
    }

    /** Records a reply we sent, so its echo in the next notification is never taken as a new inbound message. */
    suspend fun recordOutboundReply(packageName: String, threadId: String, sentText: String, nowMs: Long) = mutex.withLock {
        val text = norm(sentText)
        if (packageName.isBlank() || threadId.isBlank() || text.isEmpty()) return@withLock
        val key = ThreadKey(packageName, threadId)
        pruneEchoes(key, nowMs)
        echoes.getOrPut(key) { mutableListOf() } += OutboundEcho(text, nowMs)
        append(threads.getOrPut(key) { ArrayDeque() }, ThreadMessage(SELF, text, nowMs, true))
        evict()
    }

    private fun norm(raw: String) = raw.trim().take(maxCharsPerMessage)

    private fun append(buffer: ArrayDeque<ThreadMessage>, m: ThreadMessage) {
        buffer.addLast(m)
        while (buffer.size > maxMessagesPerThread) buffer.removeFirst()
    }

    private fun pruneEchoes(key: ThreadKey, nowMs: Long) {
        val list = echoes[key] ?: return
        list.removeAll { nowMs - it.atMs > echoSuppressionTtlMs }
        if (list.isEmpty()) echoes.remove(key)
    }

    private fun evict() {
        while (threads.size > maxTrackedThreads) {
            val eldest = threads.keys.firstOrNull() ?: break
            threads.remove(eldest)
            echoes.remove(eldest)
        }
    }

    suspend fun snapshotEnvelope(
        packageName: String,
        threadId: String,
        currentDraft: String = "",
        mode: OperatingMode = OperatingMode.CHIEF_OF_STAFF,
    ): ContextEnvelope = mutex.withLock {
        ContextEnvelope(packageName, threadId, threads[ThreadKey(packageName, threadId)]?.sortedBy { it.timestampMs }.orEmpty(), currentDraft, mode)
    }

    /** The thread in [packageName] that got a message most recently, or null. The keyboard uses this when it can't name the chat. */
    suspend fun latestThread(packageName: String): String? = mutex.withLock {
        threads.entries.filter { it.key.packageName == packageName && it.value.isNotEmpty() }
            .maxByOrNull { e -> e.value.maxOf { it.timestampMs } }?.key?.threadId
    }

    suspend fun clearPackage(packageName: String) = mutex.withLock {
        threads.keys.removeAll { it.packageName == packageName }
        echoes.keys.removeAll { it.packageName == packageName }
    }

    suspend fun clearAll() = mutex.withLock { threads.clear(); echoes.clear() }

    companion object {
        const val SELF = "SELF"
        const val SENDER_MAX = 64
    }
}
