package dev.lattice.edge.debug

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.screen.ScreenRedactor
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * "Record full requests" (#357): while [enabled], keeps the last [keep] requests and replies per engine in
 * [dir]/<engine>.jsonl, one JSON object per line, so a phone test can see exactly what a model was given
 * (system prompt, history, injected memory and screen blocks, tools, settings) and what it answered.
 *
 * The files stay in the app's private storage: nothing uploads, syncs or shares them, and the activity log
 * export does not include them. Screen blocks go through [ScreenRedactor.mask] (cards, IDs, codes);
 * images are recorded by count only. Turning the switch off deletes the files ([setEnabled]).
 */
class RequestRecorder(
    private val dir: File,
    enabled: Boolean = false,
    private val keep: Int = DEFAULT_KEEP,
    /** Engine settings for the record (thinking on/off, temperature): plain words, never secrets. */
    private val settings: (EngineId) -> Map<String, String> = { emptyMap() },
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    @Volatile var enabled: Boolean = enabled
        private set

    private val lock = Any()

    /** Turns recording on or off; off deletes every record. */
    fun setEnabled(on: Boolean) {
        synchronized(lock) {
            enabled = on
            if (!on) dir.deleteRecursively()
        }
    }

    /** Starts one record for [engine]'s stream, or null when recording is off. */
    fun begin(engine: EngineId, history: List<ChatMsg>, tools: List<ToolSpec>): Turn? =
        if (!enabled) null else Turn(engine, history, tools, runCatching { settings(engine) }.getOrDefault(emptyMap()), nowMillis())

    inner class Turn internal constructor(
        private val engine: EngineId,
        private val history: List<ChatMsg>,
        private val tools: List<ToolSpec>,
        private val settingsUsed: Map<String, String>,
        private val startedAt: Long,
    ) {
        private val reply = StringBuilder()
        private val thinking = StringBuilder()
        private val events = mutableListOf<String>()
        private var written = false

        fun onEvent(ev: ChatEvent) {
            synchronized(this) {
                when (ev) {
                    is ChatEvent.Token -> append(reply, ev.text)
                    is ChatEvent.Thinking -> append(thinking, ev.text)
                    is ChatEvent.ToolCall -> events += "tool_call ${ev.name} ${cut(ev.argumentsJson)}"
                    is ChatEvent.ToolResult -> events += "tool_result ${ev.name} ${cut(ev.output)}"
                    is ChatEvent.Working -> events += "working ${ev.note}"
                    is ChatEvent.Error -> events += "error ${ev.message}"
                    ChatEvent.Done -> events += "done"
                }
            }
        }

        /** Writes the record once; [outcome] is null on success or why the stream ended. */
        fun end(outcome: String?) {
            val line = synchronized(this) {
                if (written) return
                written = true
                toJson(outcome).toString()
            }
            write(engine, line)
        }

        private fun toJson(outcome: String?): JsonObject = buildJsonObject {
            put("at", startedAt)
            put("ms", nowMillis() - startedAt)
            put("engine", engine.name)
            put("settings", JsonObject(settingsUsed.mapValues { JsonPrimitive(it.value) }))
            put("tools", JsonArray(tools.map { JsonPrimitive(it.name) }))
            put("messages", buildJsonArray {
                history.forEach { m ->
                    add(buildJsonObject {
                        put("role", m.role.name)
                        val kind = when {
                            m.memory -> "memory"
                            m.screen -> "screen"
                            m.summary -> "summary"
                            else -> null
                        }
                        if (kind != null) put("block", kind)
                        if (m.imageCount > 0) put("images", m.imageCount)
                        put("content", cut(if (m.screen) ScreenRedactor.mask(m.content) else m.content))
                    })
                }
            })
            put("thinking", thinking.toString())
            put("reply", reply.toString())
            put("events", JsonArray(events.map { JsonPrimitive(it) }))
            if (outcome != null) put("outcome", outcome)
        }
    }

    private fun write(engine: EngineId, line: String) {
        synchronized(lock) {
            if (!enabled) return
            dir.mkdirs()
            val f = File(dir, "${engine.name.lowercase()}.jsonl")
            val lines = (if (f.isFile) f.readLines() else emptyList()) + line
            val tmp = File(dir, "${f.name}.tmp")
            tmp.writeText(lines.takeLast(keep).joinToString("\n", postfix = "\n"))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    private fun append(sb: StringBuilder, text: String) {
        if (sb.length < MAX_FIELD_CHARS) sb.append(text.take(MAX_FIELD_CHARS - sb.length))
    }

    private fun cut(s: String): String = if (s.length <= MAX_FIELD_CHARS) s else s.take(MAX_FIELD_CHARS) + " [cut]"

    companion object {
        const val DEFAULT_KEEP = 5
        /** Per message, reply and thinking text; keeps one record of a long chat to a few hundred KB. */
        const val MAX_FIELD_CHARS = 32_000
    }
}
