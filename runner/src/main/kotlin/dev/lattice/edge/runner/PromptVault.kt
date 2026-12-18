package dev.lattice.edge.runner

import java.security.MessageDigest

/** One immutable vault version (design doc 2.4): {hash, parent, author, timestamp, diff, runIds}. */
data class VaultVersion(
    val hash: String,
    val parent: String?,
    val author: String,
    val timestampMs: Long,
    val text: String,
    val diff: String,
    val runIds: List<String>,
)

/**
 * A node's append-only prompt vault. The class has no way to change or remove a version: every
 * operation returns a new vault with one more version or a moved pointer. "Current" is a pointer.
 * Rollback moves the pointer; nothing is ever rewritten.
 */
class PromptVault private constructor(
    val nodeId: String,
    val versions: List<VaultVersion>,
    val current: String?,
) {
    val currentVersion: VaultVersion? get() = current?.let { h -> versions.first { it.hash == h } }

    /**
     * Appends a version as a child of [parent] (default: the current pointer) and points at it.
     * Two edits racing from the same parent both land, as sibling versions; neither clobbers.
     */
    fun append(text: String, author: String, timestampMs: Long, parent: String? = current): PromptVault {
        require(parent == null || versions.any { it.hash == parent }) { "Parent $parent is not in the vault of $nodeId." }
        val base = parent?.let { p -> versions.first { it.hash == p }.text } ?: ""
        val hash = hashOf(nodeId, parent, author, timestampMs, text)
        if (versions.any { it.hash == hash }) return PromptVault(nodeId, versions, hash)
        val version = VaultVersion(hash, parent, author, timestampMs, text, lineDiff(base, text), emptyList())
        return PromptVault(nodeId, versions + version, hash)
    }

    /** Moves the pointer to an existing version. History is unchanged. */
    fun pointTo(hash: String): PromptVault {
        require(versions.any { it.hash == hash }) { "Version $hash is not in the vault of $nodeId." }
        return PromptVault(nodeId, versions, hash)
    }

    /** Records that [runId] used the current version, so the run can name the exact text it ran. */
    fun recordRun(runId: String): PromptVault {
        val h = current ?: error("The vault of $nodeId is empty; a run without a vault hash does not start.")
        return PromptVault(nodeId, versions.map { if (it.hash == h) it.copy(runIds = it.runIds + runId) else it }, h)
    }

    companion object {
        fun empty(nodeId: String) = PromptVault(nodeId, emptyList(), null)

        fun hashOf(nodeId: String, parent: String?, author: String, timestampMs: Long, text: String): String {
            val canonical = listOf(nodeId, parent ?: "", author, timestampMs.toString(), text).joinToString("\u0000")
            return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray()).joinToString("") { "%02x".format(it) }
        }

        /** A plain line diff: removed lines start with "-", added lines with "+". */
        fun lineDiff(before: String, after: String): String {
            val a = before.lines().filter { before.isNotEmpty() }
            val b = after.lines()
            return (a.filter { it !in b }.map { "-$it" } + b.filter { it !in a }.map { "+$it" }).joinToString("\n")
        }
    }
}
