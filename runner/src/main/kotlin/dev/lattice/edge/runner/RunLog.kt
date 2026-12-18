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
    /**
     * Length-prefixed fields, so no value can imitate a separator or the "no output" marker:
     * an absent output is "-", a present one is "=" + its text (an empty output is "=").
     */
    fun canonical(): String = listOf(threadId, seq.toString(), nodeId, state.name, output?.let { "=$it" } ?: "-", note, prevHash)
        .joinToString("") { "${it.length}:$it;" }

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

/** A stored log line that is not the torn last line could not be read: the log is damaged, never silently shortened. */
class CorruptLogException(message: String) : RuntimeException(message)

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
    private companion object { val WINDOWS = System.getProperty("os.name").orEmpty().startsWith("Windows") }
    init { dir.mkdirs() }

    private fun fileFor(threadId: String) = File(dir, "${LogRecord.sha256(threadId).take(16)}.log")

    override fun append(record: LogRecord) {
        val line = listOf(record.threadId, record.seq.toString(), record.nodeId, record.state.name, record.output?.let { "=$it" } ?: "-", record.note, record.prevHash, record.hash)
            .joinToString("\t") { esc(it) }
        // Durable before return: the runner writes RUNNING here before it calls a seat, so a crash
        // after the call can never lose the "sent" record and cause a second send.
        val f = fileFor(record.threadId)
        val created = !f.exists()
        java.io.FileOutputStream(f, true).use { out ->
            out.write((line + "\n").toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        // T12: a new log file's directory entry is made durable too. Not on Windows, where a directory
        // cannot be opened for sync; F_FULLFSYNC is not used. Any IOException reaches the runner,
        // which then stops without calling a seat.
        if (created && !WINDOWS) java.nio.channels.FileChannel.open(dir.toPath(), java.nio.file.StandardOpenOption.READ).use { it.force(true) }
    }

    override fun read(threadId: String): List<LogRecord> {
        val f = fileFor(threadId)
        if (!f.isFile) return emptyList()
        val text = f.readText()
        val lines = text.split("\n")
        // The text after the last newline is either empty or a write torn by a crash, so it is dropped.
        // Any other unreadable line means the log was damaged, and the whole log is refused.
        val body = lines.dropLast(1)
        val records = body.mapIndexed { i, line -> parse(line) ?: throw CorruptLogException("Line ${i + 1} of the log cannot be read.") }
        return records
    }

    private fun parse(line: String): LogRecord? {
        val p = line.split("\t").map { unesc(it) }
        if (p.size != 8) return null
        val state = NodeState.entries.firstOrNull { it.name == p[3] } ?: return null
        val output = when {
            p[4] == "-" -> null
            p[4].startsWith("=") -> p[4].substring(1)
            else -> return null
        }
        return LogRecord(p[0], p[1].toIntOrNull() ?: return null, p[2], state, output, p[5], p[6], p[7])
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

/**
 * Checks a thread's log: sequence numbers run 0..n-1, every hash chains from the one before, and the
 * first record is the run's start. Pass [expectedCount] / [expectedHead] (from a receipt) to also
 * catch records cut off the end, which a chain alone cannot see.
 */
object LogVerifier {
    fun verify(records: List<LogRecord>, expectedCount: Int? = null, expectedHead: String? = null): String? {
        if (records.isEmpty()) return "The log is empty."
        if (records.first().nodeId != "@run") return "Record 0 is not the run's start record."
        if (expectedCount != null && records.size != expectedCount) return "The log has ${records.size} records; the receipt says $expectedCount."
        if (expectedHead != null && records.last().hash != expectedHead) return "The last record's hash does not match the receipt."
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
