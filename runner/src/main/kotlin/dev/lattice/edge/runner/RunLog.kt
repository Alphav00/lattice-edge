package dev.lattice.edge.runner

import java.io.File
import java.security.MessageDigest

/** Node states from the design doc's 3.3 state machine; HELD is a hold node waiting for copy-out. */
enum class NodeState { IDLE, READY, RUNNING, AWAITING_APPROVAL, HELD, RETRYING, DONE, ERROR, SKIPPED, BYPASSED, MUTED }

/**
 * One checkpointed transition. [hash] = sha256(prevHash + canonical fields), so changing any byte of
 * any record breaks every hash after it. [output] is stored so a resume never reruns a done step.
 */
data class LogRecord(
    val threadId: String,
    val seq: Int,
    val nodeId: String,
    val state: NodeState,
    val output: String?,
    val note: String,
    val prevHash: String,
    val hash: String,
) {
    fun canonical(): String = listOf(threadId, seq.toString(), nodeId, state.name, output ?: "\u0001", note, prevHash).joinToString("\u0000")

    companion object {
        const val GENESIS = "0000000000000000000000000000000000000000000000000000000000000000"

        fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

        fun make(threadId: String, seq: Int, nodeId: String, state: NodeState, output: String?, note: String, prevHash: String): LogRecord {
            val draft = LogRecord(threadId, seq, nodeId, state, output, note, prevHash, "")
            return draft.copy(hash = sha256(prevHash + draft.canonical()))
        }
    }
}

/** Append-only storage for one thread's log. Every transition is written before the step continues. */
interface CheckpointStore {
    fun append(record: LogRecord)
    fun read(threadId: String): List<LogRecord>
}

class MemoryCheckpointStore : CheckpointStore {
    private val records = mutableListOf<LogRecord>()
    override fun append(record: LogRecord) { records += record }
    override fun read(threadId: String) = records.filter { it.threadId == threadId }

    /** Test hook: returns a copy with one record replaced, to prove tampering is caught. */
    fun tampered(index: Int, change: (LogRecord) -> LogRecord): MemoryCheckpointStore =
        MemoryCheckpointStore().also { copy -> records.forEachIndexed { i, r -> copy.append(if (i == index) change(r) else r) } }
}

/**
 * One file per thread, one record per line, fields tab-separated and escaped. Appending only, so a
 * crash loses at most the line being written; [read] drops a torn last line and keeps the rest.
 */
class FileCheckpointStore(private val dir: File) : CheckpointStore {
    init { dir.mkdirs() }

    private fun fileFor(threadId: String) = File(dir, "${LogRecord.sha256(threadId).take(16)}.log")

    override fun append(record: LogRecord) {
        val line = listOf(record.threadId, record.seq.toString(), record.nodeId, record.state.name, record.output ?: "\u0001", record.note, record.prevHash, record.hash)
            .joinToString("\t") { esc(it) }
        fileFor(record.threadId).appendText(line + "\n")
    }

    override fun read(threadId: String): List<LogRecord> {
        val f = fileFor(threadId)
        if (!f.isFile) return emptyList()
        return f.readLines().mapNotNull { line ->
            val p = line.split("\t").map { unesc(it) }
            if (p.size != 8) return@mapNotNull null
            val state = NodeState.entries.firstOrNull { it.name == p[3] } ?: return@mapNotNull null
            LogRecord(p[0], p[1].toIntOrNull() ?: return@mapNotNull null, p[2], state, p[4].takeIf { it != "\u0001" }, p[5], p[6], p[7])
        }
    }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")
    private fun unesc(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                out.append(when (s[i + 1]) { 't' -> '\t'; 'n' -> '\n'; else -> s[i + 1] })
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }
}

/** Checks a thread's log: sequence numbers run 0..n-1 and every hash chains from the one before. */
object LogVerifier {
    fun verify(records: List<LogRecord>): String? {
        var prev = LogRecord.GENESIS
        records.forEachIndexed { i, r ->
            if (r.seq != i) return "Record $i has seq ${r.seq}."
            if (r.prevHash != prev) return "Record $i does not chain from record ${i - 1}."
            if (LogRecord.sha256(r.prevHash + r.canonical()) != r.hash) return "Record $i was changed after it was written."
            prev = r.hash
        }
        return null
    }
}
