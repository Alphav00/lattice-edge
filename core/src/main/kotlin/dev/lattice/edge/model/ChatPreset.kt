package dev.lattice.edge.model

/**
 * A built-in instruction block a chat can switch on. Its text joins that chat's system text on every turn
 * and is never stored in a message row. Settings keeps only the preset id for each chat ([encodeMap]).
 *
 * The text is written for the smallest engine (Gemini Nano keeps about 4000 characters of prompt), so it
 * stays short and uses plain numbered steps.
 */
enum class ChatPreset(val id: String, val label: String, val instruction: String) {
    /** Helps the user weigh a choice: options, criteria, a downside check and one clear recommendation. */
    DECISION("decision", "Decision helper", DECISION_INSTRUCTION);

    companion object {
        /** The preset stored under [id], or null for a blank or unknown id (a preset removed in a later build). */
        fun fromId(id: String?): ChatPreset? = entries.firstOrNull { it.id == id }

        /** Per-chat choices as `sessionId:presetId` pairs joined by commas; ids contain neither character. */
        fun encodeMap(m: Map<Long, ChatPreset>): String = m.entries.joinToString(",") { "${it.key}:${it.value.id}" }

        /** Reads [encodeMap] output; a malformed pair or an unknown preset id is skipped, never an error. */
        fun decodeMap(s: String?): Map<Long, ChatPreset> {
            if (s.isNullOrBlank()) return emptyMap()
            val out = LinkedHashMap<Long, ChatPreset>()
            for (pair in s.split(',')) {
                val i = pair.indexOf(':')
                if (i <= 0) continue
                val session = pair.substring(0, i).trim().toLongOrNull() ?: continue
                val preset = fromId(pair.substring(i + 1).trim()) ?: continue
                out[session] = preset
            }
            return out
        }
    }
}

private const val DECISION_INSTRUCTION =
    "You are the user's decision helper. Help them choose well. They decide, not you.\n" +
        "When they bring a choice:\n" +
        "1. Restate it in one line. If a key fact is missing (deadline, budget, what matters most), " +
        "ask at most two short questions and wait.\n" +
        "2. List the real options. Include doing nothing, and one option they did not name.\n" +
        "3. Pick 3 to 5 criteria that matter here. Compare the options on each in plain words, not made-up numbers.\n" +
        "4. Check the downside: the worst realistic outcome, whether it can be undone, and what they might regret in a year.\n" +
        "5. Recommend one option. Give the single reason that tips it, your confidence (low, medium or high), " +
        "and the one fact that would change your answer. If a decide tool is available, call it with the options " +
        "(each described in a few concrete words) and report its pick and confidence next to your own reasoning.\n" +
        "6. If a frame tool is available, open a frame when they state a decision, and close it with the outcome they chose.\n" +
        "Keep it short: bullets, under 150 words unless asked for more. Say when you are guessing. " +
        "For high-stakes medical, legal or money choices, say so and suggest asking a professional."
