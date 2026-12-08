package dev.lattice.edge.engine

/**
 * Keeps chat-template turn markers out of GGUF replies (issue #47).
 *
 * Some models write their end-of-turn marker as ordinary text pieces ("<", "end_of_turn", ">")
 * instead of one control token, or stop right after the first piece. This filter:
 *  - holds back any tail that could still grow into a marker, so "<" is never shown early;
 *  - cuts the reply at the first complete marker ([push] then returns [reachedMarker] = true);
 *  - at the end of the reply ([finish]) drops a held-back marker prefix plus the whitespace before it.
 */
class TurnMarkerFilter(private val markers: List<String> = DEFAULT_MARKERS) {
    private val held = StringBuilder()

    /** True once a full marker was seen; later input is ignored. */
    var reachedMarker = false
        private set

    /** Adds a chunk; returns the text that is now safe to show (may be empty). */
    fun push(chunk: String): String {
        if (reachedMarker || chunk.isEmpty()) return ""
        held.append(chunk)
        val text = held.toString()

        val hit = markers.mapNotNull { m -> text.indexOf(m).takeIf { it >= 0 } }.minOrNull()
        if (hit != null) {
            reachedMarker = true
            held.setLength(0)
            return text.substring(0, hit).trimEnd()
        }

        // Hold a possible marker start plus the whitespace in front of it ("\n<").
        var keep = longestMarkerPrefixSuffix(text)
        while (keep < text.length && text[text.length - keep - 1].isWhitespace()) keep++
        held.setLength(0)
        held.append(text, text.length - keep, text.length)
        return text.substring(0, text.length - keep)
    }

    /** Call when generation ends; returns whatever held-back text is real reply text. */
    fun finish(): String {
        if (reachedMarker) return ""
        val text = held.toString()
        held.setLength(0)
        // The held tail is whitespace plus, at most, a marker prefix such as "<" or "<end_"; drop both.
        return text.substring(0, text.length - longestMarkerPrefixSuffix(text)).trimEnd()
    }

    /** Length of the longest suffix of [text] that is a proper prefix of some marker. */
    private fun longestMarkerPrefixSuffix(text: String): Int {
        var best = 0
        for (m in markers) {
            val max = minOf(m.length - 1, text.length)
            for (len in max downTo best + 1) {
                if (text.regionMatches(text.length - len, m, 0, len)) { best = len; break }
            }
        }
        return best
    }

    companion object {
        /** Turn/end markers used by common GGUF chat templates (Gemma, Gemma 4, ChatML, Llama 3, Phi, generic). */
        val DEFAULT_MARKERS = listOf(
            "<end_of_turn>", "<start_of_turn>",
            "<turn|>", "<|turn>",
            "<|im_end|>", "<|im_start|>",
            "<|eot_id|>", "<|start_header_id|>",
            "<|end|>", "<|user|>", "<|assistant|>", "<|system|>",
            "</s>", "<eos>",
        )
    }
}
