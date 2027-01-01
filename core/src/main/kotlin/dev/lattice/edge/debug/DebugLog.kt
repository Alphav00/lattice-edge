package dev.lattice.edge.debug

import dev.lattice.edge.engine.PromptSized
import dev.lattice.edge.engine.TurnStats
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.router.RouterEvent
import dev.lattice.edge.screen.ScreenRedactor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One line in the Debug panel (issue #61). Holds timings, engine names and error text only:
 * never prompt or reply text.
 */
data class DebugEvent(
    val atMillis: Long,
    /** Short machine word: route, first_token, done, turn_stats, fallback, error, engine_state, crash_native and similar. */
    val kind: String,
    val engine: String? = null,
    val durationMs: Long? = null,
    val detail: String = "",
)

/**
 * Ring buffer of the last [capacity] [DebugEvent]s, newest first. [persist] is called with the
 * current list after every change so the list survives the app being killed. It runs under the
 * log's lock, so it must not block or call back into this log. Saves are started in change order,
 * and that order is kept on disk because the app's persist hands each write to a single
 * background thread, which runs them in the order given.
 */
class DebugLog(
    private val capacity: Int = DEFAULT_CAPACITY,
    initial: List<DebugEvent> = emptyList(),
    private val persist: (List<DebugEvent>) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * Called with each new event, after [persist], under the same lock and with the same rules: it must
     * not block or call back into this log. The app hands it to the on-phone journal ([JournalFormat]).
     * Not called for [clear].
     */
    private val sink: (DebugEvent) -> Unit = {},
) {
    private val lock = Any()
    private val _events = MutableStateFlow(initial.sortedByDescending { it.atMillis }.take(capacity))
    val events: StateFlow<List<DebugEvent>> = _events.asStateFlow()

    fun add(kind: String, engine: String? = null, durationMs: Long? = null, detail: String = "", atMillis: Long = clock()) {
        val event = DebugEvent(atMillis, clean(kind), engine?.let { clean(it) }, durationMs, cut(clean(detail), MAX_DETAIL))
        synchronized(lock) {
            val current = _events.value
            // Events nearly always arrive newest last, so the list stays sorted with the new one in front;
            // a full sort is needed only when a clock went backwards or a caller passed an older time.
            val next = if (current.isEmpty() || event.atMillis >= current.first().atMillis) {
                (listOf(event) + current.take(capacity - 1))
            } else {
                (listOf(event) + current).sortedByDescending { it.atMillis }.take(capacity)
            }
            _events.value = next
            runCatching { persist(next) }
            runCatching { sink(event) }
        }
    }

    /**
     * Records an immutable, structured TRACE-level drop-log entry for a dropped, rejected,
     * timed-out, or failed tool call. All text fields are redacted before storage.
     */
    fun recordTraceDrop(entry: TraceDropLog): DebugEvent {
        val event = entry.toDebugEvent()
        add(
            kind = event.kind,
            engine = event.engine,
            durationMs = event.durationMs,
            detail = event.detail,
            atMillis = event.atMillis,
        )
        return event
    }

    /**
     * Adds events saved by an earlier run, read off the main thread after the log was made (hardening r1):
     * the start-up no longer waits for the file. Events this run already logged are kept; the list is
     * sorted again and cut to [capacity]. Not passed to the sink: those events are already in the journal.
     */
    fun restore(older: List<DebugEvent>) {
        if (older.isEmpty()) return
        synchronized(lock) {
            val next = (_events.value + older).distinct().sortedByDescending { it.atMillis }.take(capacity)
            _events.value = next
            runCatching { persist(next) }
        }
    }

    fun clear() {
        synchronized(lock) {
            _events.value = emptyList()
            runCatching { persist(emptyList()) }
        }
    }

    companion object {
        const val DEFAULT_CAPACITY = 100
        const val MAX_DETAIL = 300
        const val TRACE_LEVEL = "TRACE"
        const val TRACE_DROP_KIND = "trace_drop"

        private val TRACE_EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
        private val TRACE_URL_USERINFO = Regex("""(?<=://)[^/@\s]+@""")
        private val TRACE_URL_QUERY = Regex("""(?<=[A-Za-z0-9/])\?\S+""")
        private val TRACE_BEARER = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+""")
        private val TRACE_SECRET_KV = Regex(
            """(?i)\b(api[_-]?key|token|secret|password|passwd|auth|authorization|cookie|cf[-_]?access[-_]?client[-_]?secret)\s*[:=]\s*\S+""",
        )
        private val TRACE_TOKEN_CHARS = Regex("[^A-Za-z0-9._:-]+")

        /** Strips control characters and redacts common secret/PII patterns for TRACE drop-logs. */
        fun redactForTrace(text: String, limit: Int = MAX_DETAIL): String {
            var t = clean(text)
            t = TRACE_URL_USERINFO.replace(t, "")
            t = TRACE_URL_QUERY.replace(t, "?[query]")
            t = TRACE_EMAIL.replace(t, "[email]")
            t = TRACE_BEARER.replace(t, "Bearer [redacted]")
            t = TRACE_SECRET_KV.replace(t) { match -> "${match.groupValues[1]}=[redacted]" }
            return cut(ScreenRedactor.mask(t), limit)
        }

        /** Sanitizes short machine-word identifiers (tool names, reason codes). */
        fun sanitizeTraceToken(raw: String, fallback: String = "unknown", limit: Int = 64): String =
            TRACE_TOKEN_CHARS.replace(clean(raw), "_").trim('_').ifEmpty { fallback }.take(limit)

        private fun clean(s: String): String = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()

        /**
         * Cuts [text] to [limit] characters and marks the cut, so a reader never takes a partial line
         * for the whole one: a cut line ends with "…". The Debug log is Chi's evidence surface, so a
         * silent cut is a defect, not a saving (#457).
         */
        fun cut(text: String, limit: Int): String =
            if (limit <= 0) "" else if (text.length <= limit) text else text.take(limit - 1) + "…"

        /** One event per line: atMillis, kind, engine, durationMs, detail, separated by tabs. */
        fun encode(events: List<DebugEvent>): String = events.joinToString("\n") { e ->
            listOf(e.atMillis.toString(), clean(e.kind), e.engine?.let { clean(it) }.orEmpty(), e.durationMs?.toString().orEmpty(), clean(e.detail))
                .joinToString("\t")
        }

        /** Reads [encode]'s format; lines that do not parse are skipped. */
        fun decode(text: String?): List<DebugEvent> = text.orEmpty().lineSequence().mapNotNull { line ->
            val p = line.split('\t')
            val at = p.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            val kind = p.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            DebugEvent(
                atMillis = at,
                kind = kind,
                engine = p.getOrNull(2)?.takeIf { it.isNotEmpty() },
                durationMs = p.getOrNull(3)?.toLongOrNull(),
                detail = p.getOrNull(4).orEmpty(),
            )
        }.toList()

        /** One readable line, e.g. "14:03:22  fallback  GEMMA  20013 ms  no reply within 20 s". */
        fun line(e: DebugEvent): String = buildString {
            append(SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(e.atMillis)))
            append("  ").append(e.kind)
            e.engine?.let { append("  ").append(it) }
            e.durationMs?.let { append("  ").append(it).append(" ms") }
            if (e.detail.isNotEmpty()) append("  ").append(e.detail)
        }

        /** Plain text for the Copy button: one [line] per event, newest first. */
        fun asText(events: List<DebugEvent>): String = events.joinToString("\n") { line(it) }
    }
}

/**
 * Turns one chat turn's [RouterEvent]s into [DebugEvent]s: which engine started, time to the first
 * token, total time, each fallback with its reason, and each error. Make one per turn. On a finished
 * turn it also adds one [TurnStats.KIND] event (#144) for the engine that answered: numbers only.
 *
 * Not thread-safe: one recorder serves one collector, which calls [on] in order. Read [stats]
 * after that collection ends.
 */
class TurnRecorder(
    private val log: DebugLog,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Engine error text is cut to this length. The keyboard passes a short one: its source text comes from other apps. */
    private val maxErrorChars: Int = DebugLog.MAX_DETAIL,
    /** The engine's model load time for this turn ([dev.lattice.edge.engine.ChatEngine.lastLoadMs]), read when it is done. */
    private val loadMsOf: (String) -> Long? = { null },
) {
    private var engine: String? = null
    private var startedAt = 0L
    private var sawToken = false
    private var prompt: PromptSized? = null
    private var firstTokenMs: Long? = null
    private var firstOutputMs: Long? = null
    private var outputChars = 0
    private var thinkingChars = 0

    /** The stats of the finished turn, or null before Done (and after an error). */
    @Volatile
    var stats: TurnStats? = null
        private set

    fun on(ev: RouterEvent) {
        when (ev) {
            is RouterEvent.Started -> {
                start(ev.engine.name, ev.prompt)
                log.add("route", engine, detail = ev.decision.order.joinToString(" > ") { it.name })
            }
            is RouterEvent.FellBack -> {
                log.add("fallback", ev.from.name, elapsed(), "to ${ev.to.name}: ${DebugLog.cut(ev.reason, maxErrorChars)}")
                start(ev.to.name, ev.prompt)
            }
            is RouterEvent.ContextTrimmed -> log.add("trimmed", ev.engine.name, detail = "${ev.turns} messages left out or cut")
            is RouterEvent.Event -> when (val e = ev.event) {
                is ChatEvent.Token -> {
                    outputChars += e.text.length
                    if (firstOutputMs == null) firstOutputMs = elapsed()
                    if (!sawToken) {
                        sawToken = true
                        firstTokenMs = elapsed()
                        log.add("first_token", engine, firstTokenMs)
                    }
                }
                is ChatEvent.Thinking -> {
                    thinkingChars += e.text.length
                    if (firstOutputMs == null) firstOutputMs = elapsed()
                }
                is ChatEvent.Error -> log.add("error", engine, elapsed(), DebugLog.cut(e.message, maxErrorChars))
                ChatEvent.Done -> {
                    val total = elapsed()
                    log.add("done", engine, total)
                    finish(total)
                }
                else -> Unit
            }
        }
    }

    private fun finish(total: Long?) {
        val name = engine ?: return
        if (total == null) return
        val p = prompt
        val s = TurnStats(
            engine = name,
            backend = p?.backend,
            parts = p?.parts.orEmpty(),
            promptTokensEst = p?.estTokens ?: 0,
            windowTokens = p?.window,
            trimmedCount = p?.trimmed ?: 0,
            loadMs = runCatching { loadMsOf(name) }.getOrNull(),
            ttftMs = firstTokenMs,
            firstOutputMs = firstOutputMs,
            totalMs = total,
            outputChars = outputChars,
            thinkingChars = thinkingChars,
            modelFile = p?.modelFile,
        )
        stats = s
        log.add(TurnStats.KIND, name, total, s.encode())
    }

    private fun start(name: String, sized: PromptSized?) {
        engine = name
        startedAt = clock()
        sawToken = false
        prompt = sized
        firstTokenMs = null
        firstOutputMs = null
        outputChars = 0
        thinkingChars = 0
        stats = null
    }

    private fun elapsed(): Long? = if (startedAt == 0L) null else clock() - startedAt
}

/** Classification for an immutable TRACE-level tool drop-log entry. */
enum class TraceDropReason {
    DROPPED,
    REJECTED,
    TIMED_OUT,
    FAILED,
}

/**
 * Immutable, structured TRACE-level record emitted when a tool call is dropped, rejected,
 * timed out, or fails. Never stores raw argument payloads or unredacted secrets/PII.
 */
data class TraceDropLog(
    val toolName: String,
    val reason: TraceDropReason,
    val reasonCode: String,
    val argChars: Int,
    val durationMs: Long,
    val atMillis: Long = System.currentTimeMillis(),
    val level: String = DebugLog.TRACE_LEVEL,
    val detail: String = "",
) {
    /** Structured single-line detail string with secret/PII redaction and truncation applied. */
    fun toDetail(): String = buildString {
        append("level=").append(DebugLog.sanitizeTraceToken(level, DebugLog.TRACE_LEVEL, 16))
        append(" tool=").append(DebugLog.sanitizeTraceToken(toolName, "unknown_tool", 64))
        append(" reason=").append(reason.name)
        append(" code=").append(DebugLog.sanitizeTraceToken(reasonCode, reason.name.lowercase(), 32))
        append(" argChars=").append(argChars.coerceAtLeast(0))
        if (detail.isNotBlank()) {
            append(" detail=").append(DebugLog.redactForTrace(detail, 140))
        }
    }.let { DebugLog.cut(it, DebugLog.MAX_DETAIL) }

    /** Converts this record to an immutable [DebugEvent] suitable for [DebugLog] and [JournalFormat]. */
    fun toDebugEvent(): DebugEvent = DebugEvent(
        atMillis = atMillis,
        kind = DebugLog.TRACE_DROP_KIND,
        engine = null,
        durationMs = durationMs.coerceAtLeast(0L),
        detail = toDetail(),
    )
}
