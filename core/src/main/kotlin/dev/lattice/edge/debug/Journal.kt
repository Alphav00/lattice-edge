package dev.lattice.edge.debug

import dev.lattice.edge.screen.ScreenRedactor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** One line of the on-phone journal, as read back from disk. */
data class JournalRecord(
    /** Which app start wrote it; every start gets a new id. */
    val session: String,
    val event: DebugEvent,
)

/**
 * The on-phone journal: [DebugEvent]s appended one per line as JSON (JSON Lines), one file per UTC
 * day, so a few days of sessions can be copied off the phone with adb and read on a PC.
 *
 * Holds what the Debug panel holds (timings, engine and model-file names, counts, error words) and
 * never prompt, reply, memory or screen text. As a second fence, [encode] passes every text field
 * through [ScreenRedactor.mask] (card, ID and code-like digit runs) and cuts it to [MAX_TEXT].
 */
object JournalFormat {
    const val VERSION = 1
    const val MAX_TEXT = 300
    const val FILE_PREFIX = "events-"
    const val FILE_SUFFIX = ".jsonl"

    /** `events-2026-12-13.jsonl`, by UTC day, so a file's date is the same whatever the phone's time zone. */
    fun fileName(atMillis: Long): String = FILE_PREFIX + day(atMillis) + FILE_SUFFIX

    /** The UTC day (`yyyy-MM-dd`) in [fileName], or null when [name] is not a journal file name. */
    fun dayOf(name: String): String? {
        if (!name.startsWith(FILE_PREFIX) || !name.endsWith(FILE_SUFFIX)) return null
        val d = name.substring(FILE_PREFIX.length, name.length - FILE_SUFFIX.length)
        return d.takeIf { DAY.matches(it) }
    }

    fun encode(session: String, e: DebugEvent): String = buildString {
        append("{\"v\":").append(VERSION)
        append(",\"s\":").append(quote(session))
        append(",\"t\":").append(e.atMillis)
        append(",\"k\":").append(quote(text(e.kind)))
        e.engine?.let { append(",\"e\":").append(quote(text(it))) }
        e.durationMs?.let { append(",\"ms\":").append(it) }
        if (e.detail.isNotEmpty()) append(",\"d\":").append(quote(text(e.detail)))
        append('}')
    }

    /** Reads [encode]'s output; null for a line that does not parse (a half-written last line, say). */
    fun decode(line: String): JournalRecord? {
        val m = parseFlat(line) ?: return null
        val s = m["s"] as? String ?: return null
        val t = (m["t"] as? Long) ?: return null
        val k = m["k"] as? String ?: return null
        return JournalRecord(
            s,
            DebugEvent(t, k, m["e"] as? String, m["ms"] as? Long, m["d"] as? String ?: ""),
        )
    }

    private val DAY = Regex("\\d{4}-\\d{2}-\\d{2}")

    private fun day(atMillis: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(atMillis))

    private val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    /** `user:password@` before a host, and a URL's query string, where tokens and search words travel. */
    private val URL_USERINFO = Regex("(?<=://)[^/@\\s]+@")
    private val URL_QUERY = Regex("(?<=[A-Za-z0-9/])\\?\\S+")

    private fun text(s: String): String {
        var t = s.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim()
        t = URL_USERINFO.replace(t, "")
        t = URL_QUERY.replace(t, "?[query]")
        t = EMAIL.replace(t, "[email]")
        // A cut value is marked, so a reader never takes a masked-and-cut value for the whole one (#457).
        return DebugLog.cut(ScreenRedactor.mask(t), MAX_TEXT)
    }

    private fun quote(s: String): String = buildString {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }

    /** A flat JSON object of string and integer values only, which is all [encode] writes. */
    private fun parseFlat(line: String): Map<String, Any>? {
        val out = HashMap<String, Any>()
        var i = 0
        fun ws() { while (i < line.length && line[i] == ' ') i++ }
        fun str(): String? {
            if (i >= line.length || line[i] != '"') return null
            i++
            val sb = StringBuilder()
            while (i < line.length) {
                val c = line[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= line.length) return null
                        when (val n = line[i++]) {
                            '"', '\\', '/' -> sb.append(n)
                            'u' -> {
                                if (i + 4 > line.length) return null
                                sb.append(line.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: return null)
                                i += 4
                            }
                            else -> return null
                        }
                    }
                    else -> sb.append(c)
                }
            }
            return null
        }
        ws()
        if (i >= line.length || line[i] != '{') return null
        i++
        while (true) {
            ws()
            if (i < line.length && line[i] == '}') return out
            val key = str() ?: return null
            ws()
            if (i >= line.length || line[i] != ':') return null
            i++
            ws()
            if (i < line.length && line[i] == '"') {
                out[key] = str() ?: return null
            } else {
                val start = i
                while (i < line.length && (line[i].isDigit() || line[i] == '-')) i++
                out[key] = line.substring(start, i).toLongOrNull() ?: return null
            }
            ws()
            if (i < line.length && line[i] == ',') i++ else if (i < line.length && line[i] == '}') return out else return null
        }
    }
}

/**
 * How much journal the phone keeps (pure; the app does the file work). Days older than [MAX_DAYS] go,
 * then the oldest days until the rest fit in [MAX_TOTAL_BYTES]; the newest file always stays.
 * One day's file stops growing at [MAX_FILE_BYTES], so a loop that logs too much cannot fill the phone.
 */
object JournalPolicy {
    const val MAX_DAYS = 14
    const val MAX_TOTAL_BYTES = 8L * 1024 * 1024
    const val MAX_FILE_BYTES = 1024L * 1024

    /** Whether a line of [lineBytes] may be added to a day file now [currentBytes] long. */
    fun canAppend(currentBytes: Long, lineBytes: Int): Boolean = currentBytes + lineBytes <= MAX_FILE_BYTES

    /** The names (of `files` as name to size) to delete, given today's file name. Names that are not journal files are never listed. */
    fun toDelete(files: Map<String, Long>, todayName: String): List<String> {
        val today = JournalFormat.dayOf(todayName) ?: return emptyList()
        val journal = files.filterKeys { JournalFormat.dayOf(it) != null }.toSortedMap(compareBy { JournalFormat.dayOf(it)!! })
        val doomed = LinkedHashSet<String>()
        val cutoff = daysBefore(today, MAX_DAYS)
        for (name in journal.keys) if (JournalFormat.dayOf(name)!! < cutoff) doomed += name
        var total = journal.filterKeys { it !in doomed }.values.sum()
        val newest = journal.keys.lastOrNull()
        for ((name, size) in journal) {
            if (total <= MAX_TOTAL_BYTES) break
            if (name in doomed || name == newest) continue
            doomed += name
            total -= size
        }
        return doomed.toList()
    }

    /** `yyyy-MM-dd` [days] before [day]; strings compare in date order. */
    internal fun daysBefore(day: String, days: Int): String {
        val f = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val t = f.parse(day)?.time ?: return day
        return f.format(Date(t - days * 86_400_000L))
    }
}
