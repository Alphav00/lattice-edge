package dev.lattice.edge.tools

import dev.lattice.edge.gate.GateResult
import dev.lattice.edge.gate.ZeroPlaceholderGate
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
 * (made once the user tapped Allow) is the one that runs. In ConfirmationBroker a prompt can itself
 * stay open for up to [ttlMs] before the user answers, so an approval can be used up to about twice [ttlMs] after the
 * call first asked.
 *
 * A denial calls [revoke], so no approval for the same call content outlives a "Deny".
 */
class ToolCallApprovals(private val ttlMs: Long) {
    private data class Grant(val sessionId: String, val expiresAtMs: Long)

    private val grants = HashMap<String, Grant>()

    /** Records one approval for [key]. A second grant before use replaces the first; it never adds up. */
    @Synchronized
    fun grant(key: String, sessionId: String, nowMs: Long) {
        when (val keyGate = ZeroPlaceholderGate.validatePreDispatch(key, "tool_approval.key")) {
            is GateResult.HardStop -> throw IllegalArgumentException("${keyGate.failure.gateId}/${keyGate.failure.code}: ${keyGate.failure.message}")
            is GateResult.Pass -> Unit
        }
        when (val sessGate = ZeroPlaceholderGate.validatePreDispatch(sessionId, "tool_approval.session_id")) {
            is GateResult.HardStop -> throw IllegalArgumentException("${sessGate.failure.gateId}/${sessGate.failure.code}: ${sessGate.failure.message}")
            is GateResult.Pass -> Unit
        }
        grants[key] = Grant(sessionId, nowMs + ttlMs)
    }

    /** True at most once per [grant]: removes the approval for [key] and says whether it was still live. */
    @Synchronized
    fun consume(key: String, nowMs: Long): Boolean {
        val grant = grants.remove(key) ?: return false
        return grant.expiresAtMs > nowMs
    }

    /** Drops any approval for [key], used or not: a denial of the same call content wins. */
    @Synchronized
    fun revoke(key: String) {
        grants.remove(key)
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
         *
         * The key covers the exact argument map the tool runs with, value by value. It is not a
         * canonical form of the call's JSON: two encodings of the same call (say "30" and "30.0", or
         * extra whitespace) give different keys. Such a difference can only make the user be asked
         * again; it can never let one approval run a call with other content.
         */
        fun callKey(
            sessionId: String,
            tool: String,
            arguments: Map<String, String?>?,
            summary: String,
        ): String {
            when (val sessGate = ZeroPlaceholderGate.validatePreDispatch(sessionId, "tool_approval.session_id")) {
                is GateResult.HardStop -> throw IllegalArgumentException("${sessGate.failure.gateId}/${sessGate.failure.code}: ${sessGate.failure.message}")
                is GateResult.Pass -> Unit
            }
            when (val toolGate = ZeroPlaceholderGate.validatePreDispatch(tool, "tool_approval.tool")) {
                is GateResult.HardStop -> throw IllegalArgumentException("${toolGate.failure.gateId}/${toolGate.failure.code}: ${toolGate.failure.message}")
                is GateResult.Pass -> Unit
            }
            if (summary.isNotEmpty()) {
                ZeroPlaceholderGate.scanText(summary, "tool_approval.summary")?.let { f ->
                    throw IllegalArgumentException("${f.gateId}/${f.code}: ${f.message}")
                }
            }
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

        /**
         * [callKey] arguments for a call that acts on a set of record ids whose prompt shows only a
         * count: the count plus one entry per id, sorted, so the approval binds to which records and
         * not to their order. Ids are kept whole, so an id that holds a comma cannot pose as two.
         */
        fun idSetArguments(ids: Collection<String>): Map<String, String?> {
            val sorted = ids.distinct().sorted()
            val out = LinkedHashMap<String, String?>()
            out["count"] = sorted.size.toString()
            sorted.forEachIndexed { index, id -> out["id.$index"] = id }
            return out
        }
    }
}
