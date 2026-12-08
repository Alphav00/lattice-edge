package dev.lattice.edge.engine

/**
 * Hides `<think>…</think>` blocks from a streamed reply (issue #51, GGUF with thinking off).
 * llama.cpp's built-in chat templates cannot switch a model's thinking off, so the model may
 * still reason; this keeps that text out of the chat. Partial tags across chunks are held back.
 */
class ThinkBlockStripper(private val open: String = "<think>", private val close: String = "</think>") {
    private val buf = StringBuilder()
    private var inThink = false

    fun push(chunk: String): String {
        buf.append(chunk)
        val out = StringBuilder()
        while (true) {
            val text = buf.toString()
            if (!inThink) {
                val i = text.indexOf(open)
                if (i >= 0) {
                    out.append(text, 0, i)
                    buf.setLength(0); buf.append(text, i + open.length, text.length)
                    inThink = true
                    continue
                }
                val keep = partialSuffix(text, open)
                out.append(text, 0, text.length - keep)
                buf.setLength(0); buf.append(text, text.length - keep, text.length)
                return out.toString()
            } else {
                val i = text.indexOf(close)
                if (i >= 0) {
                    buf.setLength(0); buf.append(text.substring(i + close.length).trimStart())
                    inThink = false
                    continue
                }
                val keep = partialSuffix(text, close)
                buf.setLength(0); buf.append(text, text.length - keep, text.length)
                return out.toString()
            }
        }
    }

    /** Text still held at the end: shown unless it is inside an unclosed think block. */
    fun finish(): String = if (inThink) "" else buf.toString().also { buf.setLength(0) }

    private fun partialSuffix(text: String, tag: String): Int {
        for (len in minOf(tag.length - 1, text.length) downTo 1) {
            if (text.regionMatches(text.length - len, tag, 0, len)) return len
        }
        return 0
    }
}
