package dev.lattice.edge.agent

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** What [PdfText.extract] found in a PDF file. */
sealed interface PdfTextResult {
    /** [text] is the readable text of the file; [streams] counts the content streams that held text. */
    data class Text(val text: String, val streams: Int) : PdfTextResult

    /** The file parsed, but it holds no readable text (a scan, or a page that only draws shapes). */
    data class NoText(val reason: String) : PdfTextResult
}

/**
 * Reads the text of a small PDF with no library: the file's Flate-compressed content streams are
 * inflated with the JDK's [Inflater], and the text-showing operators inside them (`Tj`, `TJ`, `'`,
 * `"`) are decoded into plain text lines.
 *
 * The limits are the point of the design, not a gap:
 *  - a font that maps text through a custom `/ToUnicode` table renders as its raw bytes, so an
 *    unusual embedded font can show wrong glyphs; a file with no text layer shows nothing;
 *  - a stream with a filter other than Flate is skipped rather than guessed at;
 *  - a file with no readable text says "no text in this file" instead of returning an empty string,
 *    so the caller can tell "nothing to read" from "read and found nothing".
 *
 * Nothing here opens a file, keeps state or reaches the network: it takes bytes and returns text, so
 * a test can drive it and the app can call it from the picked-file reader.
 */
object PdfText {
    /** The one sentence a caller shows when a PDF holds no text. */
    const val NO_TEXT = "no text in this file"

    /** The largest inflated content stream this build reads, in bytes (16 MB). */
    const val MAX_STREAM_BYTES = 16 * 1024 * 1024

    /** The most content streams (pages) this build reads from one PDF. */
    const val MAX_PAGES = 50

    /** The most text, in characters, this build keeps from one PDF. */
    const val MAX_TOTAL_CHARS = 1_000_000

    fun extract(bytes: ByteArray): PdfTextResult {
        if (bytes.size < 8 || !looksLikePdf(bytes)) {
            return PdfTextResult.NoText("not a PDF file")
        }
        // One char per byte: markers ("stream", "endstream", "/Filter") are ASCII, and the byte
        // offsets stay true because Latin-1 maps byte to char one to one.
        val whole = String(bytes, Charsets.ISO_8859_1)
        val out = StringBuilder()
        var streamsWithText = 0
        var totalChars = 0
        var truncated = false
        val streams = contentStreams(whole, bytes)
        for ((i, stream) in streams.withIndex()) {
            if (i >= MAX_PAGES) {
                truncated = true
                break
            }
            val content = decodeText(stream)
            if (content.isBlank()) continue
            if (totalChars + content.length > MAX_TOTAL_CHARS) {
                truncated = true
                break
            }
            out.append(content)
            if (out.isNotEmpty() && !out.endsWith("\n")) out.append('\n')
            streamsWithText++
            totalChars += content.length
        }
        if (truncated) {
            out.append("\n[truncated: document exceeded the page or size cap]")
        }
        val text = tidy(out.toString())
        if (text.isBlank()) return PdfTextResult.NoText(NO_TEXT)
        return PdfTextResult.Text(text, streamsWithText)
    }

    private fun looksLikePdf(bytes: ByteArray): Boolean =
        String(bytes, 0, minOf(bytes.size, 8), Charsets.ISO_8859_1).startsWith("%PDF-")

    /** One content stream: the bytes between `stream` and `endstream`, and the dictionary before it. */
    private class Stream(val dictionary: String, val body: ByteArray)

    private fun contentStreams(whole: String, bytes: ByteArray): List<Stream> {
        val out = ArrayList<Stream>()
        var from = 0
        while (true) {
            val start = whole.indexOf("stream", from)
            if (start < 0) break
            // "endstream" also matches "stream": skip a marker that is the tail of that word.
            if (start >= 3 && whole.regionMatches(start - 3, "end", 0, 3)) {
                from = start + 6
                continue
            }
            var bodyStart = start + "stream".length
            if (bodyStart < whole.length && whole[bodyStart] == '\r') bodyStart++
            if (bodyStart < whole.length && whole[bodyStart] == '\n') bodyStart++
            val end = whole.indexOf("endstream", bodyStart)
            if (end < 0) break
            val dictOpen = whole.lastIndexOf("<<", start)
            val dictionary = if (dictOpen >= 0 && dictOpen < start) whole.substring(dictOpen, start) else ""
            if (end > bodyStart) out += Stream(dictionary, bytes.copyOfRange(bodyStart, end))
            from = end + "endstream".length
        }
        return out
    }

    /** The stream's text operators as plain text; blank when the stream holds no text. */
    private fun decodeText(stream: Stream): String {
        val dictionary = stream.dictionary.replace(" ", "").replace("\r", "").replace("\n", "")
        val inflated = when {
            "/FlateDecode" in dictionary || "/Fl" in dictionary -> inflate(stream.body) ?: return ""
            // A filter this build does not know is not guessed at: it is left alone.
            "/Filter" in dictionary -> return ""
            else -> stream.body
        }
        if (inflated.isEmpty()) return ""
        return showText(String(inflated, Charsets.ISO_8859_1))
    }

    private fun inflate(body: ByteArray): ByteArray? {
        val inflater = Inflater()
        try {
            inflater.setInput(body)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var guard = 0
            while (!inflater.finished() && guard++ < MAX_STREAM_BYTES / buffer.size) {
                val read = try {
                    inflater.inflate(buffer)
                } catch (e: DataFormatException) {
                    return null
                }
                if (read == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buffer, 0, read)
                    if (out.size() > MAX_STREAM_BYTES) return null
                }
            }
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    /**
     * Walks the content stream and keeps only what a page shows as text: the string operands of
     * `Tj`, `TJ`, `'` and `"`, with a line break at every position change (`Td`, `TD`, `T*`) and a
     * space where the `TJ` array's kerning is wide enough to separate two words.
     */
    private fun showText(content: String): String {
        val out = StringBuilder()
        val operand = StringBuilder()
        val array = StringBuilder()
        var inArray = false
        var i = 0
        fun lineBreak() {
            if (out.isNotEmpty() && !out.endsWith("\n")) out.append('\n')
        }
        fun flushOperand() {
            if (operand.isNotEmpty()) out.append(operand)
            operand.setLength(0)
        }
        while (i < content.length) {
            val c = content[i]
            when {
                c == '%' -> {
                    while (i < content.length && content[i] != '\n' && content[i] != '\r') i++
                }
                c == '(' -> {
                    val read = readLiteral(content, i)
                    if (read != null) {
                        if (inArray) array.append(read.first) else operand.append(read.first)
                        i = read.second
                    } else {
                        i++
                    }
                }
                c == '<' && i + 1 < content.length && content[i + 1] != '<' -> {
                    val read = readHex(content, i)
                    if (read != null) {
                        if (inArray) array.append(read.first) else operand.append(read.first)
                        i = read.second
                    } else {
                        i++
                    }
                }
                c == '[' -> {
                    inArray = true
                    array.setLength(0)
                    operand.setLength(0)
                    i++
                }
                c == ']' -> {
                    inArray = false
                    operand.append(array)
                    array.setLength(0)
                    i++
                }
                c.isWhitespace() || c == '<' || c == '>' -> i++
                c.isDigit() || c == '-' || c == '+' || c == '.' -> {
                    val start = i
                    i++
                    while (i < content.length && (content[i].isDigit() || content[i] == '.' || content[i] == '-' || content[i] == '+')) i++
                    val number = content.substring(start, i).toDoubleOrNull()
                    // A wide negative adjustment inside a TJ array is a word gap, not a letter gap.
                    if (inArray && number != null && number < -100) array.append(' ')
                }
                else -> {
                    val start = i
                    while (i < content.length && !content[i].isWhitespace() && content[i] != '(' && content[i] != ')' &&
                        content[i] != '[' && content[i] != ']' && content[i] != '<' && content[i] != '>'
                    ) {
                        i++
                    }
                    val word = content.substring(start, i)
                    when (word) {
                        "Tj" -> flushOperand()
                        "TJ" -> flushOperand()
                        "'" -> {
                            lineBreak()
                            flushOperand()
                        }
                        "\"" -> {
                            lineBreak()
                            flushOperand()
                        }
                        "Td", "TD", "T*", "Tm" -> {
                            lineBreak()
                            operand.setLength(0)
                        }
                        else -> operand.setLength(0)
                    }
                }
            }
        }
        return out.toString()
    }

    /** A `( )` string: its text and the index after the closing bracket. Null when it never closes. */
    private fun readLiteral(content: String, open: Int): Pair<String, Int>? {
        val out = StringBuilder()
        var i = open + 1
        while (i < content.length) {
            val c = content[i]
            when (c) {
                '\\' -> {
                    i++
                    if (i >= content.length) break
                    when (val e = content[i]) {
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        '(', ')', '\\' -> out.append(e)
                        '\r' -> if (i + 1 < content.length && content[i + 1] == '\n') i++
                        '\n' -> Unit
                        in '0'..'7' -> {
                            var value = 0
                            var digits = 0
                            while (digits < 3 && i < content.length && content[i] in '0'..'7') {
                                value = value * 8 + (content[i] - '0')
                                i++
                                digits++
                            }
                            i--
                            out.append(value.toChar())
                        }
                        else -> out.append(e)
                    }
                    i++
                }
                ')' -> return out.toString() to i + 1
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return null
    }

    /** A `< >` hex string: its text and the index after the closing bracket. */
    private fun readHex(content: String, open: Int): Pair<String, Int>? {
        val close = content.indexOf('>', open + 1)
        if (close < 0) return null
        val digits = content.substring(open + 1, close).filter { it.isLetterOrDigit() }
        val bytes = ByteArray((digits.length + 1) / 2)
        var index = 0
        var k = 0
        while (k < digits.length) {
            val pair = digits.substring(k, minOf(k + 2, digits.length))
            bytes[index++] = pair.toIntOrNull(16)?.toByte() ?: 0
            k += 2
        }
        val text = when {
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            else -> String(bytes, Charsets.ISO_8859_1)
        }
        return text to close + 1
    }

    /** One line per shown line, no runs of blank lines, no trailing spaces. */
    private fun tidy(raw: String): String {
        val lines = raw.split('\n', '\r').map { it.trimEnd() }
        val out = StringBuilder()
        var blankRun = 0
        for (line in lines) {
            if (line.isBlank()) {
                blankRun++
                if (blankRun > 1) continue
                if (out.isNotEmpty()) out.append('\n')
            } else {
                blankRun = 0
                if (out.isNotEmpty() && !out.endsWith("\n")) out.append('\n')
                out.append(line)
            }
        }
        return out.toString().trim()
    }
}
