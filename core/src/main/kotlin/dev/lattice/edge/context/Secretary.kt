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
 * Gate before the Secretary drafts or sends. Testing round (SCREEN_RULES_OFF) allows every app; otherwise it fails closed.
 * Autonomous sends always carry the "[Auto-reply] " prefix ([SecretaryReplyFormatter]), whatever this says.
 */
object CoreGatePolicy {
    fun allows(packageName: String, ownPackage: String): Boolean {
        if (packageName.isBlank() || packageName == ownPackage) return false
        return dev.lattice.edge.router.PrivacyFilter.SCREEN_RULES_OFF
    }
}

/** A MessagingStyle message is the user's own when it has no person, or its person matches the style's user by key, else by name. */
object SelfSender {
    fun isSelf(personPresent: Boolean, personKey: String?, personName: String?, userKey: String?, userName: String?): Boolean {
        if (!personPresent) return true
        if (!personKey.isNullOrBlank() && !userKey.isNullOrBlank()) return personKey == userKey
        return !personName.isNullOrBlank() && !userName.isNullOrBlank() && personName == userName
    }
}
