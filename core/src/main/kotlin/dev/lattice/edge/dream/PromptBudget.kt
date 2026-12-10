package dev.lattice.edge.dream

import dev.lattice.edge.engine.ContextBudget

/** One line a pass may show the model. [id] is only for the caller's bookkeeping; [text] is one line. */
data class PromptItem(val id: String, val text: String)

data class PackedPrompt(
    val text: String,
    val includedIds: List<String>,
    val droppedIds: List<String>,
    val estTokens: Int,
    /** The fixed [header] alone did not fit, so nothing was packed. */
    val headerOverBudget: Boolean,
)

/**
 * Packs a dream prompt into the input cap of [INPUT_TOKEN_CAP] tokens, estimated with the same
 * estimator as [ContextBudget]: 3.5 characters per token, dense characters (such as CJK) at one token
 * each. That is stricter than characters / 4, so do not change it to /4. The header (instructions and format) is always first and never cut.
 * Items are added in the order given while they fit; an item that does not fit is dropped whole and
 * the next one is tried. Every item is cut to [ITEM_MAX_CHARS] on one line first.
 */
object PromptBudget {
    const val INPUT_TOKEN_CAP = 2_000
    const val ITEM_MAX_CHARS = 400

    private val LINE_BREAKS = Regex("[\\r\\n\\u000B\\u000C\\u0085\\u2028\\u2029]")
    private val BIDI = Regex("[\\u061C\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")

    /** [text] on one line (every line break and line or paragraph separator a space, bidi controls removed), cut to [maxChars]. */
    fun oneLine(text: String, maxChars: Int = ITEM_MAX_CHARS): String {
        val flat = BIDI.replace(LINE_BREAKS.replace(text, " "), "").trim()
        if (flat.length <= maxChars) return flat
        var end = maxChars
        if (end > 0 && flat[end - 1].isHighSurrogate()) end--
        return flat.substring(0, end)
    }

    fun pack(header: String, items: List<PromptItem>, capTokens: Int = INPUT_TOKEN_CAP): PackedPrompt {
        val headerTokens = ContextBudget.estimate(header)
        if (headerTokens > capTokens) return PackedPrompt("", emptyList(), items.map { it.id }, 0, true)
        val sb = StringBuilder(header)
        val included = ArrayList<String>()
        val dropped = ArrayList<String>()
        for (item in items) {
            val line = "\n" + oneLine(item.text)
            // Estimating the whole text each time keeps the sum exact for the estimator's rounding.
            if (ContextBudget.estimate(sb.toString() + line) <= capTokens) {
                sb.append(line)
                included.add(item.id)
            } else {
                dropped.add(item.id)
            }
        }
        val text = sb.toString()
        return PackedPrompt(text, included, dropped, ContextBudget.estimate(text), false)
    }
}
