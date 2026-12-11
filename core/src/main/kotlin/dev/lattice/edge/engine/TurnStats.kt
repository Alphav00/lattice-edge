package dev.lattice.edge.engine

import java.util.Locale

/**
 * The prompt an engine was given, by size only (#144): what the Router fitted for it, split into
 * [PromptPart]s. Carried on [dev.lattice.edge.router.RouterEvent.Started] and
 * [dev.lattice.edge.router.RouterEvent.FellBack]. Numbers and names only, never text.
 */
data class PromptSized(
    /** Estimated tokens per part. */
    val parts: Map<PromptPart, Int>,
    /** Estimated prompt tokens; the sum of [parts]. */
    val estTokens: Int,
    /** The engine's context window, or null when the Router fits nothing for it. */
    val window: Int? = null,
    /** Messages the fit left out or cut. */
    val trimmed: Int = 0,
    /** The engine's backend word ([ChatEngine.backendLabel]), or null. */
    val backend: String? = null,
    /** The model file's name ([ChatEngine.modelFileLabel]), never a path, or null. */
    val modelFile: String? = null,
)

/**
 * One finished turn, by numbers (#144). Token counts are estimates unless [engineTokens] is set.
 * Holds integers, engine and part names, and the backend word only: never prompt, reply, memory or screen text.
 */
data class TurnStats(
    val engine: String,
    val backend: String? = null,
    val parts: Map<PromptPart, Int> = emptyMap(),
    val promptTokensEst: Int = 0,
    val windowTokens: Int? = null,
    val trimmedCount: Int = 0,
    val loadMs: Long? = null,
    /** From the engine's start to its first token, or null when no token came. */
    val ttftMs: Long? = null,
    /**
     * From the engine's start to its first output of any kind (reply or thinking), or null when none came.
     * The decode span starts here, since [outputTokens] counts thinking too. Null means [ttftMs].
     */
    val firstOutputMs: Long? = null,
    val totalMs: Long = 0,
    val outputChars: Int = 0,
    val thinkingChars: Int = 0,
    /** Output tokens as the engine counted them, or null to estimate from [outputChars]. */
    val engineTokens: Int? = null,
    /** The model file's name, never a path, or null when the engine does not say. */
    val modelFile: String? = null,
) {
    /** True when [outputTokens] is an estimate. */
    val outputEstimated: Boolean get() = engineTokens == null

    /** [engineTokens], else reply and thinking characters / 4. */
    val outputTokens: Int get() = engineTokens ?: ((outputChars + thinkingChars) / CHARS_PER_TOKEN)

    /** Start of the decode span: the first output of any kind, else the first reply token. */
    private val decodeStartMs: Long? get() = firstOutputMs ?: ttftMs

    /** Output tokens per second after the first output; null under 1 token or under [MIN_SPAN_MS]. */
    val decodeTokPerSec: Double?
        get() {
            val first = decodeStartMs ?: return null
            val span = totalMs - first
            if (outputTokens < 1 || span < MIN_SPAN_MS) return null
            return outputTokens * 1000.0 / span
        }

    /** Prompt tokens per second before the first output, load time taken out; null when not computable. */
    val prefillTokPerSec: Double?
        get() {
            val first = decodeStartMs ?: return null
            val span = first - (loadMs ?: 0)
            if (promptTokensEst < 1 || span < MIN_SPAN_MS) return null
            return promptTokensEst * 1000.0 / span
        }

    /** One compact `key=value` line for the debug log, under [MAX_ENCODED] characters. */
    fun encode(): String = buildList {
        add("eng=${word(engine)}")
        backend?.let { add("be=${word(it)}") }
        add("in=$promptTokensEst")
        windowTokens?.let { add("win=$it") }
        if (trimmedCount > 0) add("trim=$trimmedCount")
        loadMs?.let { add("load=$it") }
        ttftMs?.let { add("ttft=$it") }
        firstOutputMs?.let { add("first=$it") }
        add("total=$totalMs")
        add("outc=$outputChars")
        if (thinkingChars > 0) add("think=$thinkingChars")
        engineTokens?.let { add("outt=$it") }
        PromptPart.entries.forEach { p -> parts[p]?.takeIf { it > 0 }?.let { add("p.${p.key}=$it") } }
        modelFile?.let { add("file=${fileWord(it)}") }
    }.let { fit(it) }

    /** Prompt size, the two largest added parts and decode rate, e.g. "~4.1k prompt · mem 1.2k · screen 900 · ~6 tok/s". */
    fun hubLine(): String = buildList {
        add("~${tokens(promptTokensEst)} prompt")
        parts.filterKeys { it != PromptPart.USER && it != PromptPart.HISTORY }
            .entries.sortedByDescending { it.value }.take(2)
            .forEach { (p, t) -> add("${p.key} ${tokens(t)}") }
        decodeTokPerSec?.let { add("${mark()}${rate(it)} tok/s") }
    }.joinToString(" · ")

    /** The line under a chat reply, e.g. "~1.2k tok in · TTFT 3.4 s · ~12 tok/s · 18 s". */
    fun replyLine(): String = buildList {
        add("~${tokens(promptTokensEst)} tok in")
        ttftMs?.let { add("TTFT ${seconds(it)}") }
        decodeTokPerSec?.let { add("${mark()}${rate(it)} tok/s") }
        add(seconds(totalMs))
    }.joinToString(" · ")

    private fun mark(): String = if (outputEstimated) "~" else ""

    companion object {
        const val KIND = "turn_stats"
        const val MAX_ENCODED = 280
        const val MIN_SPAN_MS = 50L
        const val CHARS_PER_TOKEN = 4

        private fun word(s: String): String = s.replace(Regex("[^A-Za-z0-9_.+-]"), "_").take(40)

        /** The last path segment only, as a [word]. */
        fun fileWord(s: String): String = word(s.substringAfterLast('/').substringAfterLast('\\'))

        /** Joins whole pairs, dropping pairs from the end until the line fits [MAX_ENCODED]; never cuts a value. */
        private fun fit(pairs: List<String>): String {
            var n = pairs.size
            while (n > 1 && pairs.take(n).sumOf { it.length } + n - 1 > MAX_ENCODED) n--
            return pairs.take(n).joinToString(" ")
        }

        /** "900", "1.2k", "12k". */
        fun tokens(n: Int): String = when {
            n < 1_000 -> n.toString()
            n < 9_950 -> String.format(Locale.ROOT, "%.1fk", n / 1000.0)
            else -> "${maxOf(10, n / 1000)}k"
        }

        /** "0.4 s", "3.4 s", "18 s". */
        fun seconds(ms: Long): String =
            if (ms < 9_950) String.format(Locale.ROOT, "%.1f s", ms / 1000.0) else "${maxOf(10L, ms / 1000)} s"

        private fun rate(r: Double): String =
            if (r < 9.95) String.format(Locale.ROOT, "%.1f", r) else maxOf(10, r.toInt()).toString()

        /** Reads [encode]'s line; null when it has no engine. Unknown keys are skipped. */
        fun decode(line: String): TurnStats? {
            val kv = line.split(' ').mapNotNull { pair ->
                val at = pair.indexOf('=')
                if (at <= 0) null else pair.substring(0, at) to pair.substring(at + 1)
            }.toMap()
            val engine = kv["eng"]?.takeIf { it.isNotEmpty() } ?: return null
            val parts = kv.mapNotNull { (k, v) ->
                if (!k.startsWith("p.")) return@mapNotNull null
                val p = PromptPart.ofKey(k.removePrefix("p.")) ?: return@mapNotNull null
                v.toIntOrNull()?.let { p to it }
            }.toMap()
            return TurnStats(
                engine = engine,
                backend = kv["be"],
                parts = parts,
                promptTokensEst = kv["in"]?.toIntOrNull() ?: 0,
                windowTokens = kv["win"]?.toIntOrNull(),
                trimmedCount = kv["trim"]?.toIntOrNull() ?: 0,
                loadMs = kv["load"]?.toLongOrNull(),
                ttftMs = kv["ttft"]?.toLongOrNull(),
                firstOutputMs = kv["first"]?.toLongOrNull(),
                totalMs = kv["total"]?.toLongOrNull() ?: 0,
                outputChars = kv["outc"]?.toIntOrNull() ?: 0,
                thinkingChars = kv["think"]?.toIntOrNull() ?: 0,
                engineTokens = kv["outt"]?.toIntOrNull(),
                modelFile = kv["file"],
            )
        }
    }
}
