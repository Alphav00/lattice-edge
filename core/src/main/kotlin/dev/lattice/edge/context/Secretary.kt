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
