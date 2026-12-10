package dev.lattice.edge.tts

/**
 * Turns a reply that is still streaming into plain sentences a voice can start on (#126), with the
 * same markdown stripping and sentence split as a finished reply ([SpeechText.plainParagraphs],
 * [SpeechText.sentences]). Pure: feed it the cumulative text after every delta with [update], then
 * the final text with [finish].
 *
 * What is held back until it is settled: the last sentence (it may still grow), anything from an
 * unclosed ``` fence on (code is never read), and the tail from an unbalanced `**`, backtick or
 * link bracket in the last paragraph. Short sentences (under [minChars]) are joined to the next one,
 * so "Sure." is not an utterance of its own.
 */
class SentenceStreamer(private val minChars: Int = MIN_CHARS) {
    sealed interface Update {
        /** New sentences to speak, in order; never repeats one already emitted. */
        data class Emit(val sentences: List<String>) : Update
        /** The text is no longer an extension of what was read (an engine fallback started over). */
        data object Restart : Update
        data object None : Update
    }

    private var seen = ""
    private var used = 0
    private val pending = StringBuilder()

    /**
     * Feeds the whole reply so far. On [Update.Restart] the streamer has started over empty: feed
     * [cumulative] again to read the new text from its start.
     */
    fun update(cumulative: String): Update {
        if (!cumulative.startsWith(seen)) {
            reset()
            return Update.Restart
        }
        seen = cumulative
        val (text, closed) = settled(cumulative)
        val all = sentencesOf(text)
        // The last sentence may still grow, unless a code fence has already ended its paragraph.
        val ready = if (closed) all else all.dropLast(1)
        return emit(ready).let { if (it.isEmpty()) Update.None else Update.Emit(it) }
    }

    /**
     * The rest of the reply once it is final: everything not emitted yet, the held tail included.
     * Call [update] with [final] first when it may not extend what was fed (it would be a restart).
     */
    fun finish(final: String): List<String> {
        seen = final
        val out = emit(sentencesOf(final)).toMutableList()
        val tail = pending.toString().trim()
        pending.setLength(0)
        if (tail.isNotEmpty()) out += tail
        return out
    }

    private fun reset() {
        seen = ""
        used = 0
        pending.setLength(0)
    }

    /** Sentences from index [used] on, merged so none is shorter than [minChars] (the last may wait in [pending]). */
    private fun emit(all: List<String>): List<String> {
        if (all.size <= used) return emptyList()
        val out = ArrayList<String>()
        for (s in all.subList(used, all.size)) {
            if (pending.isNotEmpty()) pending.append(' ')
            pending.append(s)
            if (pending.length >= minChars) {
                out += pending.toString()
                pending.setLength(0)
            }
        }
        used = all.size
        return out
    }

    companion object {
        const val MIN_CHARS = 20

        private val FENCE = Regex("(?m)^[ \\t]*```")

        private fun sentencesOf(markdown: String): List<String> =
            SpeechText.plainParagraphs(markdown).flatMap { SpeechText.sentences(it) }

        /**
         * The part of [text] whose markdown can no longer change: cut at an unclosed code fence, then
         * in the last paragraph at an unbalanced bold, inline code or link. The flag is true when an
         * open fence was the cut, so the text before it is complete.
         */
        internal fun settled(text: String): Pair<String, Boolean> {
            val t = text
            val fences = FENCE.findAll(t).toList()
            if (fences.size % 2 == 1) return t.substring(0, fences.last().range.first) to true
            val paraStart = t.lastIndexOf("\n\n").let { if (it < 0) 0 else it + 2 }
            var cut = t.length
            val para = t.substring(paraStart)
            val bold = Regex("\\*\\*").findAll(para).toList()
            if (bold.size % 2 == 1) cut = minOf(cut, paraStart + bold.last().range.first)
            val ticks = para.withIndex().filter { it.value == '`' }
            if (ticks.size % 2 == 1) cut = minOf(cut, paraStart + ticks.last().index)
            val open = para.lastIndexOf('[')
            if (open >= 0) {
                val close = para.indexOf(']', open)
                val linkOpen = close >= 0 && para.startsWith("](", close) && para.indexOf(')', close) < 0
                if (close < 0 || linkOpen) cut = minOf(cut, paraStart + open)
            }
            return t.substring(0, cut) to false
        }
    }
}
