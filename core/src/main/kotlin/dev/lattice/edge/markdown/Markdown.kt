package dev.lattice.edge.markdown

/**
 * A run of inline text with one style. Adjacent runs with equal style are merged, so a plain
 * paragraph is a single span. [url] is set only for http and https links.
 */
data class Span(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val strike: Boolean = false,
    val code: Boolean = false,
    val url: String? = null,
)

sealed interface Block {
    data class Paragraph(val spans: List<Span>) : Block
    data class Heading(val level: Int, val spans: List<Span>) : Block

    /** One list line. [depth] is 0 for the outermost level; [number] is null for a bullet. */
    data class ListItem(val depth: Int, val number: Int?, val spans: List<Span>) : Block
    data class Quote(val blocks: List<Block>) : Block

    /**
     * [closed] is false while a streamed fence has not ended yet. A table that is too big or
     * ragged for [Table] arrives here as raw lines.
     */
    data class CodeBlock(val language: String?, val text: String, val closed: Boolean) : Block

    /**
     * A pipe table. [header] and every row have exactly [align].size cells, each cell a run of
     * inline spans. Use [toCsv] to copy it out.
     */
    data class Table(val header: List<List<Span>>, val rows: List<List<List<Span>>>, val align: List<Align>) : Block {
        /** RFC 4180 text: header first, comma separated, a cell quoted when it holds a comma, quote or line break. */
        fun toCsv(): String {
            fun cell(spans: List<Span>): String {
                val t = spans.joinToString("") { it.text }
                return if (t.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + t.replace("\"", "\"\"") + "\"" else t
            }
            return (listOf(header) + rows).joinToString("\r\n") { r -> r.joinToString(",") { cell(it) } }
        }
    }

    /** A valid ```chart fence. An invalid or still-streaming one stays a [CodeBlock]. */
    data class Chart(val spec: ChartSpec) : Block
    object Rule : Block
}

enum class Align { START, CENTER, END }

/**
 * Small, pure markdown parser for chat replies. Never throws; unclosed or unknown markers stay
 * literal text, so calling it on every growing prefix of a streamed reply never loses characters.
 * Cost is linear in the input (times a small constant nesting bound).
 */
object Markdown {
    fun parse(source: String): List<Block> = parseLines(splitLines(source), 0)

    /**
     * Streaming helper: length of the longest prefix of [source] that ends just after a newline
     * (0 if there is none). Parse that prefix and show the rest with [withPlainTail], so a parse
     * never ends mid-line or mid-word.
     */
    fun stableLength(source: String): Int = source.lastIndexOf('\n') + 1

    /**
     * Appends the not-yet-parsed [tail] (text that arrived after the parsed prefix) to [blocks]
     * without losing or repeating a character. The tail joins the last paragraph or open code
     * block, so it never starts a new block mid-paragraph; otherwise it becomes a plain paragraph.
     */
    fun withPlainTail(blocks: List<Block>, tail: String): List<Block> {
        if (tail.isEmpty()) return blocks
        val last = blocks.lastOrNull()
        val head = if (last == null) blocks else blocks.subList(0, blocks.size - 1)
        return when {
            last is Block.Paragraph -> head + Block.Paragraph(last.spans + Span("\n" + tail))
            last is Block.CodeBlock && !last.closed -> head + last.copy(text = last.text + tail)
            else -> blocks + Block.Paragraph(listOf(Span(tail)))
        }
    }

    private const val MAX_QUOTE_DEPTH = 4
    private const val MAX_LIST_DEPTH = 5
    private const val MAX_TABLE_COLS = 12
    private const val MAX_TABLE_ROWS = 200
    private val SEP_CELL = Regex(":?-+:?")

    private fun splitLines(s: String): List<String> {
        val out = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\n' || c == '\r') {
                out.add(s.substring(start, i))
                if (c == '\r' && i + 1 < s.length && s[i + 1] == '\n') i++
                start = i + 1
            }
            i++
        }
        out.add(s.substring(start))
        return out
    }

    /** Width of the leading whitespace (tab counts 4) and the rest of the line. */
    private fun splitIndent(line: String): Pair<Int, String> {
        var w = 0
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == ' ') w++ else if (c == '\t') w += 4 else break
            i++
        }
        return w to line.substring(i)
    }

    private class Fence(val ch: Char, val len: Int, val lang: String?)

    private fun fenceOpen(body: String): Fence? {
        if (body.length < 3) return null
        val ch = body[0]
        if (ch != '`' && ch != '~') return null
        var r = 0
        while (r < body.length && body[r] == ch) r++
        if (r < 3) return null
        val info = body.substring(r).trim()
        if (ch == '`' && info.contains('`')) return null
        val lang = info.takeWhile { !it.isWhitespace() }.ifEmpty { null }
        return Fence(ch, r, lang)
    }

    private fun isFenceClose(body: String, f: Fence): Boolean {
        val t = body.trim()
        if (t.length < f.len) return false
        return t.all { it == f.ch }
    }

    private fun isRule(body: String): Boolean {
        val s = body.filter { !it.isWhitespace() }
        return s.length >= 3 && (s[0] == '-' || s[0] == '*' || s[0] == '_') && s.all { it == s[0] }
    }

    private fun headingLevel(body: String): Int {
        var h = 0
        while (h < body.length && body[h] == '#') h++
        if (h == 0 || h > 6) return 0
        return if (h == body.length || body[h] == ' ' || body[h] == '\t') h else 0
    }

    private fun isBullet(body: String) =
        body.length > 1 && (body[0] == '-' || body[0] == '*' || body[0] == '+') && (body[1] == ' ' || body[1] == '\t')

    /** Digits-then-marker length of an ordered item, or 0. */
    private fun orderedPrefix(body: String): Int {
        var d = 0
        while (d < body.length && d < 10 && body[d] in '0'..'9') d++
        if (d == 0 || d > 9 || d + 1 >= body.length) return 0
        if (body[d] != '.' && body[d] != ')') return 0
        return if (body[d + 1] == ' ' || body[d + 1] == '\t') d else 0
    }

    private fun isTableSep(line: String): Boolean {
        val t = line.trim()
        return t.contains('|') && t.contains('-') && t.all { it == '|' || it == '-' || it == ':' || it == ' ' || it == '\t' }
    }

    /** Cells of one table line: outer pipes dropped, `\\|` kept as a literal pipe. */
    private fun splitCells(line: String): List<String> {
        var t = line.trim()
        if (t.startsWith("|")) t = t.substring(1)
        if (t.endsWith("|") && !t.endsWith("\\|")) t = t.substring(0, t.length - 1)
        val cells = ArrayList<String>()
        val sb = StringBuilder()
        var k = 0
        while (k < t.length) {
            val c = t[k]
            if (c == '\\' && k + 1 < t.length && t[k + 1] == '|') { sb.append('|'); k += 2; continue }
            if (c == '|') { cells.add(sb.toString().trim()); sb.setLength(0) } else sb.append(c)
            k++
        }
        cells.add(sb.toString().trim())
        return cells
    }

    /**
     * Header line, separator line, then data lines. Null (so the caller keeps the raw lines)
     * when the header and separator disagree on the column count, there are more than
     * [MAX_TABLE_COLS] columns or [MAX_TABLE_ROWS] rows, or a row has a non-empty cell past the last header column (empty extra cells are dropped).
     */
    private fun buildTable(raw: List<String>): Block.Table? {
        val head = splitCells(raw[0])
        val sep = splitCells(raw[1])
        if (head.size != sep.size || head.size > MAX_TABLE_COLS || raw.size - 2 > MAX_TABLE_ROWS) return null
        if (!sep.all { SEP_CELL.matches(it) }) return null
        val align = sep.map {
            val l = it.startsWith(":")
            val r = it.endsWith(":")
            if (l && r) Align.CENTER else if (r) Align.END else Align.START
        }
        val rows = ArrayList<List<List<Span>>>()
        for (n in 2 until raw.size) {
            val c = splitCells(raw[n])
            if (c.size > head.size && c.drop(head.size).any { it.isNotEmpty() }) return null
            rows.add(List(head.size) { idx -> parseInline(c.getOrElse(idx) { "" }) })
        }
        return Block.Table(head.map { parseInline(it) }, rows, align)
    }

    private fun startsBlock(body: String): Boolean {
        return fenceOpen(body) != null || (headingLevel(body) > 0 && body.trim('#', ' ', '\t').isNotEmpty()) || isRule(body) ||
            body.startsWith(">") || isBullet(body) || orderedPrefix(body) > 0
    }

    private fun parseLines(lines: List<String>, qd: Int): List<Block> {
        val out = ArrayList<Block>()
        val listStack = ArrayList<Int>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.isBlank()) { i++; continue }
            val (indent, body) = splitIndent(line)

            val fence = fenceOpen(body)
            if (fence != null) {
                listStack.clear()
                val sb = StringBuilder()
                var j = i + 1
                var closed = false
                while (j < lines.size) {
                    val l = lines[j]
                    if (isFenceClose(l, fence)) { closed = true; j++; break }
                    if (sb.isNotEmpty() || j > i + 1) sb.append('\n')
                    sb.append(stripIndent(l, indent))
                    j++
                }
                val chart = if (closed && fence.lang.equals("chart", ignoreCase = true)) ChartSpec.parse(sb.toString()) else null
                out.add(if (chart != null) Block.Chart(chart) else Block.CodeBlock(fence.lang, sb.toString(), closed))
                i = j
                continue
            }

            if (body.contains('|') && i + 1 < lines.size && isTableSep(lines[i + 1])) {
                listStack.clear()
                val raw = ArrayList<String>()
                raw.add(body)
                var j = i + 1
                while (j < lines.size && lines[j].isNotBlank() && lines[j].contains('|')) {
                    raw.add(lines[j].trim())
                    j++
                }
                out.add(buildTable(raw) ?: Block.CodeBlock(null, raw.joinToString("\n"), true))
                i = j
                continue
            }

            val h = headingLevel(body)
            var headingText = ""
            if (h > 0) {
                var content = body.substring(h).trim()
                var e = content.length
                while (e > 0 && content[e - 1] == '#') e--
                if (e < content.length && (e == 0 || content[e - 1] == ' ')) content = content.substring(0, e).trimEnd()
                headingText = content
            }
            if (h > 0 && headingText.isNotEmpty()) {
                listStack.clear()
                val content = headingText
                out.add(Block.Heading(h, parseInline(content)))
                i++
                continue
            }

            if (isRule(body)) {
                listStack.clear()
                out.add(Block.Rule)
                i++
                continue
            }

            if (body.startsWith(">") && qd < MAX_QUOTE_DEPTH) {
                listStack.clear()
                val inner = ArrayList<String>()
                var j = i
                while (j < lines.size) {
                    val b = splitIndent(lines[j]).second
                    if (!b.startsWith(">")) break
                    var r = b.substring(1)
                    if (r.startsWith(" ")) r = r.substring(1)
                    inner.add(r)
                    j++
                }
                out.add(Block.Quote(parseLines(inner, qd + 1)))
                i = j
                continue
            }

            val bullet = isBullet(body)
            val ordered = if (!bullet) orderedPrefix(body) else 0
            if (bullet || ordered > 0) {
                while (listStack.isNotEmpty() && listStack.last() > indent) listStack.removeAt(listStack.size - 1)
                if (listStack.isEmpty() || listStack.last() < indent) listStack.add(indent)
                val depth = minOf(listStack.size - 1, MAX_LIST_DEPTH)
                val first = if (bullet) body.substring(2) else body.substring(ordered + 2)
                val sb = StringBuilder(first.trim())
                var j = i + 1
                while (j < lines.size) {
                    val l = lines[j]
                    if (l.isBlank()) break
                    val (ind2, b2) = splitIndent(l)
                    if (ind2 <= indent || startsBlock(b2)) break
                    sb.append('\n').append(b2.trim())
                    j++
                }
                val number = if (bullet) null else body.substring(0, ordered).toIntOrNull()
                out.add(Block.ListItem(depth, number, parseInline(sb.toString())))
                i = j
                continue
            }

            listStack.clear()
            val sb = StringBuilder(body.trimEnd())
            var j = i + 1
            while (j < lines.size) {
                val l = lines[j]
                if (l.isBlank()) break
                val b2 = splitIndent(l).second
                if (startsBlock(b2)) break
                if (b2.contains('|') && j + 1 < lines.size && isTableSep(lines[j + 1])) break
                sb.append('\n').append(b2.trimEnd())
                j++
            }
            out.add(Block.Paragraph(parseInline(sb.toString())))
            i = j
        }
        return out
    }

    private fun stripIndent(l: String, upTo: Int): String {
        var k = 0
        while (k < l.length && k < upTo && l[k] == ' ') k++
        return l.substring(k)
    }

    /** Parses inline markup of one paragraph, heading or list item. */
    fun parseInline(text: String): List<Span> = Inline(text).run()

    /** [text] with its inline markup removed: what a one-line title shows (AUD-012). */
    fun plainInline(text: String): String = parseInline(text).joinToString("") { it.text }
}

private const val MAX_NEST = 4
private const val MAX_URL = 2048

private class Style(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val strike: Boolean = false,
    val url: String? = null,
)

private class Inline(private val t: String) {
    private val n = t.length
    private val out = ArrayList<Span>()
    private val codeEnd = IntArray(n)
    private val skip = IntArray(n)
    private val match = IntArray(n) { -1 }
    private var urlBudget = 16L * n + 4096

    init {
        prepareCode()
        prepareBrackets()
    }

    fun run(): List<Span> {
        parse(0, n, Style(), 0)
        return out
    }

    private fun prepareCode() {
        val starts = ArrayList<Int>()
        val lens = ArrayList<Int>()
        var i = 0
        while (i < n) {
            if (t[i] == '`') {
                var j = i
                while (j < n && t[j] == '`') j++
                starts.add(i); lens.add(j - i)
                i = j
            } else i++
        }
        if (starts.size < 2) return
        val nextSame = IntArray(starts.size) { -1 }
        val last = HashMap<Int, Int>()
        for (r in starts.indices.reversed()) {
            nextSame[r] = last[lens[r]] ?: -1
            last[lens[r]] = r
        }
        var r = 0
        while (r < starts.size) {
            val q = nextSame[r]
            if (q >= 0) {
                val s = starts[r]
                val e = starts[q] + lens[q]
                codeEnd[s] = e
                for (k in s until e) skip[k] = e
                r = q + 1
            } else r++
        }
    }

    private fun prepareBrackets() {
        if (t.indexOf('[') < 0) return
        val stack = IntArray(n)
        var sp = 0
        var i = 0
        while (i < n) {
            if (skip[i] > 0) { i = skip[i]; continue }
            when (t[i]) {
                '\\' -> { i += 2; continue }
                '[' -> stack[sp++] = i
                ']' -> if (sp > 0) match[stack[--sp]] = i
            }
            i++
        }
    }

    private fun emit(text: String, st: Style, code: Boolean = false) {
        if (text.isEmpty()) return
        val last = out.lastOrNull()
        if (!code && last != null && !last.code && last.bold == st.bold && last.italic == st.italic &&
            last.strike == st.strike && last.url == st.url
        ) {
            out[out.size - 1] = last.copy(text = last.text + text)
        } else if (code) {
            out.add(Span(text, url = st.url, code = true))
        } else {
            out.add(Span(text, st.bold, st.italic, st.strike, false, st.url))
        }
    }

    private fun failIndex(c: Char, k: Int) = when (c) { '*' -> k - 1; '_' -> 2 + k; else -> 6 }

    private fun parse(lo: Int, hi: Int, st: Style, depth: Int) {
        val sb = StringBuilder()
        val failFrom = IntArray(7) { Int.MAX_VALUE }
        fun flush() { emit(sb.toString(), st); sb.setLength(0) }
        var i = lo
        while (i < hi) {
            val c = t[i]
            when (c) {
                '\\' -> {
                    if (i + 1 < hi && t[i + 1].code < 128 && !t[i + 1].isLetterOrDigit() && !t[i + 1].isWhitespace()) {
                        sb.append(t[i + 1]); i += 2
                    } else { sb.append(c); i++ }
                }
                '`' -> {
                    var r = i
                    while (r < hi && t[r] == '`') r++
                    val e = codeEnd[i]
                    if (e > 0 && e <= hi) {
                        val len = r - i
                        var body = t.substring(r, e - len)
                        if (body.length >= 2 && body.startsWith(" ") && body.endsWith(" ") && body.isNotBlank()) {
                            body = body.substring(1, body.length - 1)
                        }
                        flush()
                        emit(body, st, code = true)
                        i = e
                    } else { sb.append(t, i, r); i = r }
                }
                '*', '_', '~' -> {
                    var r = i
                    while (r < hi && t[r] == c) r++
                    val rl = r - i
                    var opened = false
                    val k = if (c == '~') (if (rl == 2) 2 else 0) else if (rl <= 3) rl else 0
                    if (k > 0 && depth < MAX_NEST && r < hi && !t[r].isWhitespace() &&
                        (c != '_' || i == 0 || !t[i - 1].isLetterOrDigit())
                    ) {
                        val fi = failIndex(c, k)
                        if (r < failFrom[fi]) {
                            val q = findCloser(c, k, r, hi)
                            if (q >= 0) {
                                flush()
                                val inner = when (c) {
                                    '~' -> Style(st.bold, st.italic, true, st.url)
                                    else -> Style(st.bold || k >= 2, st.italic || k == 1 || k == 3, st.strike, st.url)
                                }
                                parse(r, q, inner, depth + 1)
                                i = q + k
                                opened = true
                            } else failFrom[fi] = r
                        }
                    }
                    if (!opened) { sb.append(t, i, r); i = r }
                }
                '[' -> {
                    var done = false
                    val m = match[i]
                    // `![alt](url)` is an image: the spec leaves images as plain text, so it never becomes a link.
                    val image = i > 0 && t[i - 1] == '!'
                    if (!image && st.url == null && depth < MAX_NEST && m > i && m + 1 < hi && m < hi && t[m + 1] == '(') {
                        val end = urlEnd(m + 2, hi)
                        if (end != null) {
                            val url = safeUrl(t.substring(m + 2, end.first))
                            if (url != null) {
                                flush()
                                parse(i + 1, m, Style(st.bold, st.italic, st.strike, url), depth + 1)
                                i = end.second
                                done = true
                            }
                        }
                    }
                    if (!done) { sb.append(c); i++ }
                }
                else -> { sb.append(c); i++ }
            }
        }
        flush()
    }

    /** Finds a closing run of exactly [k] [c] at or after [from]+1, or -1. */
    private fun findCloser(c: Char, k: Int, from: Int, hi: Int): Int {
        var j = from
        while (j < hi) {
            val e = skip[j]
            if (e > 0) { j = e; continue }
            val ch = t[j]
            if (ch == '\\') { j += 2; continue }
            if (ch == c) {
                var r = j
                while (r < hi && t[r] == c) r++
                if (r - j == k && j > from && !t[j - 1].isWhitespace() && (c != '_' || r >= n || !t[r].isLetterOrDigit())) return j
                j = r
            } else j++
        }
        return -1
    }

    /** Parses `url)` or `url "title")` starting at [s]; returns (end of url, index after the paren). */
    private fun urlEnd(s: Int, hi: Int): Pair<Int, Int>? {
        if (urlBudget <= 0) return null
        val cap = minOf(hi, s + MAX_URL)
        var j = s
        var d = 0
        while (j < cap) {
            urlBudget--
            val ch = t[j]
            if (ch.isWhitespace()) break
            if (ch == '(') d++
            else if (ch == ')') {
                if (d == 0) return if (j > s) j to j + 1 else null
                d--
            }
            j++
        }
        if (j >= cap || j == s) return null
        val urlEnd = j
        while (j < cap && t[j].isWhitespace()) { urlBudget--; j++ }
        if (j >= cap || (t[j] != '"' && t[j] != '\'')) return null
        val cap2 = minOf(hi, j + MAX_URL)
        while (j < cap2) {
            urlBudget--
            if (t[j] == ')') return urlEnd to j + 1
            j++
        }
        return null
    }

    /**
     * Returns the url with a lowercased scheme if it is a plain http or https address, else null.
     * Rejects userinfo (an '@' in the authority) and any character outside 0x21..0x7E, which
     * covers whitespace, control, zero-width and bidi characters.
     */
    private fun safeUrl(url: String): String? {
        if (url.any { it.code < 0x21 || it.code > 0x7E }) return null
        // Browsers read a backslash as '/', so `https://evil.com\.good.com` would open evil.com while reading like good.com.
        if ('\\' in url) return null
        val scheme = when {
            url.startsWith("https://", ignoreCase = true) -> "https://"
            url.startsWith("http://", ignoreCase = true) -> "http://"
            else -> return null
        }
        val rest = url.substring(scheme.length)
        val authority = rest.takeWhile { it != '/' && it != '?' && it != '#' }
        if (authority.isEmpty() || authority.contains('@')) return null
        return scheme + rest
    }
}
