package dev.lattice.edge.tts

import dev.lattice.edge.markdown.Block
import dev.lattice.edge.markdown.Markdown
import dev.lattice.edge.markdown.Span

/**
 * Turns a markdown reply into plain chunks a speech engine can read. Android's TextToSpeech takes
 * at most about 4000 characters per utterance (getMaxSpeechInputLength), so long replies are split
 * at sentence ends into chunks of at most [MAX_CHUNK] characters.
 */
object SpeechText {
    const val MAX_CHUNK = 3_900

    /** Plain-text chunks of [markdown], in reading order; empty when there is nothing to say. */
    fun chunks(markdown: String, max: Int = MAX_CHUNK): List<String> {
        require(max >= 1)
        val out = ArrayList<String>()
        val cur = StringBuilder()
        fun flush() {
            val t = cur.toString().trim()
            if (t.isNotEmpty()) out += t
            cur.setLength(0)
        }
        for (para in plainParagraphs(markdown)) {
            for (sentence in sentences(para)) {
                for (piece in hardSplit(sentence, max)) {
                    val sep = if (cur.isEmpty()) 0 else 1
                    if (cur.length + sep + piece.length > max) flush()
                    if (cur.isNotEmpty()) cur.append(' ')
                    cur.append(piece)
                }
            }
        }
        flush()
        return out
    }

    /** First piece of a remote voice's chunk: short, so the first audio comes back quickly. */
    const val FIRST_PIECE = 120

    /** Second piece: larger, but small enough to be ready about when the first one has been heard. */
    const val SECOND_PIECE = 200

    /**
     * Piece limits for a remote voice whose largest piece is [max]: [FIRST_PIECE], then
     * [SECOND_PIECE], then [max] for the rest (each capped at [max]).
     */
    fun growingSizes(max: Int): List<Int> {
        require(max >= 1)
        return listOf(minOf(FIRST_PIECE, max), minOf(SECOND_PIECE, max), max)
    }

    /**
     * Packs already-plain [text] into pieces of at most [max] characters, cut at sentence ends (and
     * at spaces inside an over-long sentence). Used by remote voices, which answer faster for short
     * requests. Empty when [text] is blank.
     */
    fun pieces(text: String, max: Int): List<String> = pieces(text, listOf(max))

    /**
     * Like [pieces] with one limit, but piece i is at most [sizes] at i (the last size for every
     * piece after that). Whole sentences are packed while they fit; a sentence longer than the
     * limit is cut at the last space before it (or hard, without one) and its rest starts the next
     * piece. With [growingSizes] the first piece is the opening sentence (or sentences) within
     * [FIRST_PIECE] characters. Empty when [text] is blank.
     */
    fun pieces(text: String, sizes: List<Int>): List<String> {
        require(sizes.isNotEmpty() && sizes.all { it >= 1 })
        val queue = ArrayDeque(sentences(text.replace(WS, " ").trim()))
        val out = ArrayList<String>()
        while (queue.isNotEmpty()) {
            val max = sizes[minOf(out.size, sizes.lastIndex)]
            val cur = StringBuilder()
            while (queue.isNotEmpty()) {
                val s = queue.first()
                val sep = if (cur.isEmpty()) 0 else 1
                if (cur.length + sep + s.length <= max) {
                    if (sep == 1) cur.append(' ')
                    cur.append(s)
                    queue.removeFirst()
                    continue
                }
                if (cur.isEmpty()) {
                    // One sentence longer than the limit: cut it at a word boundary.
                    val cut = s.lastIndexOf(' ', max).takeIf { it > 0 } ?: max
                    cur.append(s.substring(0, cut).trim())
                    val rest = s.substring(cut).trim()
                    if (rest.isEmpty()) queue.removeFirst() else queue[0] = rest
                }
                break
            }
            out += cur.toString()
        }
        return out
    }

    /** Markdown stripped to readable paragraphs. Code blocks (and raw tables) are not read out. */
    fun plainParagraphs(markdown: String): List<String> {
        val out = ArrayList<String>()
        fun walk(blocks: List<Block>) {
            for (b in blocks) when (b) {
                is Block.Paragraph -> out += spans(b.spans)
                is Block.Heading -> out += spans(b.spans).let { endSentence(it) }
                is Block.ListItem -> out += spans(b.spans).let { endSentence(it) }
                is Block.Quote -> walk(b.blocks)
                is Block.CodeBlock, Block.Rule -> Unit
            }
        }
        walk(Markdown.parse(markdown))
        return out.map { it.replace(WS, " ").trim() }.filter { it.isNotEmpty() && it.any(Char::isLetterOrDigit) }
    }

    /** Splits [text] after ., !, ? or … followed by whitespace. */
    fun sentences(text: String): List<String> =
        text.split(SENTENCE_END).map { it.trim() }.filter { it.isNotEmpty() }

    private fun spans(s: List<Span>): String = s.joinToString("") { it.text }

    /** A heading or list item read on its own gets a full stop, so the engine pauses after it. */
    private fun endSentence(t: String): String {
        val s = t.trim()
        return if (s.isEmpty() || s.last() in ".!?…:;") s else "$s."
    }

    /** A "sentence" longer than [max] is cut at the last space before the limit (or hard, without one). */
    private fun hardSplit(s: String, max: Int): List<String> {
        if (s.length <= max) return listOf(s)
        val out = ArrayList<String>()
        var rest = s
        while (rest.length > max) {
            val cut = rest.lastIndexOf(' ', max).takeIf { it > 0 } ?: max
            out += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    private val WS = Regex("\\s+")
    private val SENTENCE_END = Regex("(?<=[.!?…])\\s+")
}
