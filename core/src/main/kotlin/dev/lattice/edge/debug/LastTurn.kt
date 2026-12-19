package dev.lattice.edge.debug

/**
 * What the on-device model was handed for the last chat turn (Chi 2026-12-19 wants to see exactly what it
 * receives on its end, for one previous turn). In memory only, one turn, replaced by the next; shown in
 * Status > Debug with Copy. Never written to disk or sent anywhere.
 */
object LastTurn {
    /** What a conversation was built with. A reused conversation keeps the [Build] of the turn that built it. */
    data class Build(
        val systemText: String,
        /** Earlier turns handed in as the conversation's starting messages: role word to text. */
        val earlier: List<Pair<String, String>>,
        val tools: List<String>,
        val thinking: Boolean?,
        /** Null: the model's own limit. */
        val maxOutputTokens: Int?,
        val sampler: String,
    )

    data class Record(
        val engine: String,
        val model: String,
        val backend: String,
        val reused: Boolean,
        /** Turns the kept conversation had already taken in since it was built (0 when just built). */
        val turnsSinceBuild: Int,
        val build: Build,
        val sent: String,
        val reply: String = "",
        val thinkingText: String = "",
        val toolCalls: List<String> = emptyList(),
        val finished: Boolean = false,
    )

    @Volatile var last: Record? = null
        private set

    fun put(r: Record) { last = r }
    fun update(f: (Record) -> Record) { last?.let { last = f(it) } }
    fun clear() { last = null }

    /** Plain text for the Debug card and its Copy button. Every field is labelled; nothing is shortened. */
    fun text(r: Record): String = buildString {
        appendLine("ENGINE: ${r.engine} | model ${r.model} | backend ${r.backend}")
        appendLine(
            if (r.reused) "CONVERSATION: reused (built earlier; took in ${r.turnsSinceBuild} more turn(s) since). The model got only SENT below on top of it."
            else "CONVERSATION: built for this turn from SYSTEM + EARLIER, then SENT.",
        )
        appendLine("THINKING: ${r.build.thinking?.let { if (it) "on" else "off" } ?: "model default"} | MAX OUTPUT TOKENS: ${r.build.maxOutputTokens ?: "model default"} | SAMPLER: ${r.build.sampler}")
        appendLine("TOOLS (${r.build.tools.size}): ${r.build.tools.joinToString(", ").ifEmpty { "none" }}")
        appendLine("--- SYSTEM ---")
        appendLine(r.build.systemText.ifEmpty { "(none)" })
        appendLine("--- EARLIER (${r.build.earlier.size}) ---")
        r.build.earlier.forEach { (role, text) -> appendLine("[$role] $text") }
        appendLine("--- SENT ---")
        appendLine(r.sent)
        appendLine("--- TOOL CALLS (${r.toolCalls.size}) ---")
        r.toolCalls.forEach { appendLine(it) }
        appendLine("--- THINKING TEXT ---")
        appendLine(r.thinkingText.ifEmpty { "(none)" })
        appendLine("--- REPLY${if (r.finished) "" else " (not finished)"} ---")
        append(r.reply)
    }
}
