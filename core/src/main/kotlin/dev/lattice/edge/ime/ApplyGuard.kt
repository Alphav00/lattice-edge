package dev.lattice.edge.ime

import dev.lattice.edge.hash.sha256

/** Identity of the focused editor (package + fieldId). */
data class EditorIdentity(val packageName: String, val fieldId: Int)

/** Absolute range in the host field plus the exact text read there (spec 3.4). */
data class SourceRange(val start: Int, val end: Int, val text: String, val editor: EditorIdentity) {
    init { require(start in 0..end && end - start == text.length) { "bad range" } }
}

/** Minimal write/read port onto an InputConnection, so the guard is testable on the JVM. */
interface FieldPort {
    fun beginBatchEdit(): Boolean
    fun endBatchEdit(): Boolean
    /** Text at absolute [start, end), or null when it cannot be read. */
    fun readRange(start: Int, end: Int): String?
    fun setSelection(start: Int, end: Int): Boolean
    fun commitText(text: String): Boolean
    fun currentEditor(): EditorIdentity?
}

/** Single-use permission to write one specific candidate into one specific range. */
class DiffApproval internal constructor(val candidateHash: String, val range: SourceRange, internal val generation: Long) {
    internal var used = false
}

/** Single-use permission to undo one specific Apply. */
class UndoApproval internal constructor(val appliedHash: String, val start: Int, val length: Int, val original: String, val editor: EditorIdentity) {
    internal var used = false
}

sealed interface WriteResult {
    data class Applied(val undo: UndoApproval) : WriteResult
    data object Undone : WriteResult
    data class Refused(val reason: String) : WriteResult
}

/**
 * The only range writer (spec 4.4 FieldWriter). Approvals are minted by [approve] (Apply handler only)
 * and invalidated by [invalidate] (Cycle, new candidate, onStartInput*).
 */
class FieldWriter(private val port: FieldPort) {
    private var generation = 0L
    private var undoSlot: UndoApproval? = null

    fun invalidate() { generation++; undoSlot = null }

    /** Called only from the Apply button handler with the visible candidate. Null range = offsets unknown. */
    fun approve(candidate: String, range: SourceRange?): DiffApproval? =
        range?.let { DiffApproval(sha256(candidate), it, generation) }

    fun apply(approval: DiffApproval?, candidate: String): WriteResult {
        if (approval == null) return WriteResult.Refused("Can't locate text in this field")
        if (approval.used || approval.generation != generation) return WriteResult.Refused("Approval expired")
        if (approval.candidateHash != sha256(candidate)) return WriteResult.Refused("Candidate changed")
        approval.used = true
        val r = approval.range
        port.beginBatchEdit()
        try {
            if (port.currentEditor() != r.editor) return WriteResult.Refused("Text changed, rerun")
            if (port.readRange(r.start, r.end) != r.text) return WriteResult.Refused("Text changed, rerun")
            if (!port.setSelection(r.start, r.end) || !port.commitText(candidate)) return WriteResult.Refused("Write failed")
        } finally { port.endBatchEdit() }
        val undo = UndoApproval(sha256(candidate), r.start, candidate.length, r.text, r.editor)
        undoSlot = undo
        return WriteResult.Applied(undo)
    }

    fun undo(approval: UndoApproval?): WriteResult {
        if (approval == null || approval.used || approval !== undoSlot) return WriteResult.Refused("Undo not available")
        approval.used = true
        undoSlot = null
        port.beginBatchEdit()
        try {
            if (port.currentEditor() != approval.editor) return WriteResult.Refused("Text changed, can't undo")
            val now = port.readRange(approval.start, approval.start + approval.length)
            if (now == null || sha256(now) != approval.appliedHash) return WriteResult.Refused("Text changed, can't undo")
            if (!port.setSelection(approval.start, approval.start + approval.length) || !port.commitText(approval.original)) return WriteResult.Refused("Write failed")
        } finally { port.endBatchEdit() }
        return WriteResult.Undone
    }
}
