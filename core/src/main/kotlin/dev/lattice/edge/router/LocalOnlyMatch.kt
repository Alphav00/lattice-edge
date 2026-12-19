package dev.lattice.edge.router

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream

/**
 * Whether a tool call's arguments carry a phone-only value (Gemini audit r1 of the web tools gate). The JSON is
 * decoded for real (every key and string, all escapes), each string is %-decoded up to [MAX_PASSES] times both
 * with `+` as a space and with `+` kept, and text is compared without case and with whitespace runs as one space.
 * Not caught, by design and named in the packet: values shorter than the redaction minimum, base64, reversed or
 * split across fields.
 */
object LocalOnlyMatch {
    const val MAX_PASSES = 4

    fun carries(values: Collection<String>, arguments: String): Boolean {
        val needles = values.map(::norm).filter { it.isNotEmpty() }
        if (needles.isEmpty()) return false
        val forms = texts(arguments).map(::norm)
        return needles.any { n -> forms.any { it.contains(n) } }
    }

    /** Every text form of [arguments] worth comparing: raw, each decoded JSON string, and their %-decodings. */
    fun texts(arguments: String): Set<String> {
        val strings = runCatching { leaves(Json.parseToJsonElement(arguments)) }.getOrDefault(emptyList())
        return (strings + arguments + unescape(arguments)).flatMapTo(LinkedHashSet()) { decodings(it) }
    }

    private fun leaves(e: JsonElement): List<String> = when (e) {
        is JsonPrimitive -> listOf(e.content)
        is JsonArray -> e.flatMap(::leaves)
        is JsonObject -> e.entries.flatMap { (k, v) -> listOf(k) + leaves(v) }
    }

    /** [s] and its repeated %-decodings (until nothing changes or [MAX_PASSES]), with `+` read both ways. */
    fun decodings(s: String): Set<String> {
        val out = linkedSetOf(s)
        for (plusAsSpace in listOf(true, false)) {
            var cur = s
            for (pass in 1..MAX_PASSES) {
                val next = percentDecode(cur, plusAsSpace)
                out += next
                if (next == cur) break
                cur = next
            }
        }
        return out
    }

    /** Lenient %-decoding: a `%` not followed by two hex digits stays as it is; %-bytes are read as UTF-8. */
    fun percentDecode(s: String, plusAsSpace: Boolean): String {
        val out = StringBuilder(s.length)
        val run = ByteArrayOutputStream()
        fun flush() { if (run.size() > 0) { out.append(String(run.toByteArray(), Charsets.UTF_8)); run.reset() } }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length && hex(s[i + 1]) >= 0 && hex(s[i + 2]) >= 0) {
                run.write(hex(s[i + 1]) * 16 + hex(s[i + 2])); i += 3
            } else {
                flush()
                out.append(if (c == '+' && plusAsSpace) ' ' else c); i++
            }
        }
        flush()
        return out.toString()
    }

    private val escape = Regex("""\\(u[0-9a-fA-F]{4}|.)""")

    /** JSON string escapes undone by hand, for arguments that are not valid JSON (a model can emit broken JSON). */
    fun unescape(s: String): String = escape.replace(s) { m ->
        val e = m.groupValues[1]
        when {
            e.length == 5 -> e.substring(1).toInt(16).toChar().toString()
            e == "n" -> "\n"
            e == "t" -> "\t"
            e == "r" -> "\r"
            e == "b" -> "\b"
            e == "f" -> "\u000c"
            else -> e
        }
    }

    private fun hex(c: Char): Int = Character.digit(c, 16)

    private val space = Regex("\\s+")
    private fun norm(s: String) = s.lowercase().replace(space, " ").trim()
}
