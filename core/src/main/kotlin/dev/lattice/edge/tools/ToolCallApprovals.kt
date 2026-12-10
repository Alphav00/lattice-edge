package dev.lattice.edge.tools

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Single-use approvals for side-effect tool calls.
 *
 * An approval is bound to a [callKey] that this phone computes from the session, the tool name and
 * the exact arguments that will run, never to an id the server sends (an Open WebUI tool call id).
 * [consume] hands each approval out once and then forgets it, so one tap runs one call: a later
 * call with the same content asks again, and a call with other content never matches.
 *
 * An approval that nobody has used yet lapses [ttlMs] after it was given. That covers the queued
 * path: the call that asked has already returned "pending", and the model's next identical call
 * (made once the user tapped Allow) is the one that runs.
 */
class ToolCallApprovals(private val ttlMs: Long) {
    private data class Grant(val sessionId: String, val expiresAtMs: Long)

    private val grants = HashMap<String, Grant>()

    /** Records one approval for [key]. A second grant before use replaces the first; it never adds up. */
    @Synchronized
    fun grant(key: String, sessionId: String, nowMs: Long) {
        grants[key] = Grant(sessionId, nowMs + ttlMs)
    }

    /** True at most once per [grant]: removes the approval for [key] and says whether it was still live. */
    @Synchronized
    fun consume(key: String, nowMs: Long): Boolean {
        val grant = grants.remove(key) ?: return false
        return grant.expiresAtMs > nowMs
    }

    @Synchronized
    fun revokeSession(sessionId: String) {
        grants.entries.removeIf { it.value.sessionId == sessionId }
    }

    @Synchronized
    fun pruneExpired(nowMs: Long) {
        grants.entries.removeIf { it.value.expiresAtMs <= nowMs }
    }

    @Synchronized
    fun size(): Int = grants.size

    companion object {
        /**
         * SHA-256 over a length-prefixed encoding of the session, the tool, and either the parsed
         * [arguments] (sorted by name; a JSON null differs from a missing name) or, for callers that
         * have no arguments, the [summary] the user saw. The two kinds never collide.
         */
        fun callKey(
            sessionId: String,
            tool: String,
            arguments: Map<String, String?>?,
            summary: String,
        ): String {
            val sb = StringBuilder()
            fun field(value: String?) {
                if (value == null) sb.append("n;") else sb.append(value.length).append(':').append(value).append(';')
            }
            field(sessionId)
            field(tool)
            if (arguments != null) {
                field("args")
                for ((name, value) in arguments.toSortedMap()) {
                    field(name)
                    field(value)
                }
            } else {
                field("summary")
                field(summary)
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(sb.toString().toByteArray(StandardCharsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
