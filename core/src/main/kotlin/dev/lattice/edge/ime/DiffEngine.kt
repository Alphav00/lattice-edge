package dev.lattice.edge.ime

sealed interface DiffSpan {
    val text: String
    data class Equal(override val text: String) : DiffSpan
    data class Delete(override val text: String) : DiffSpan
    data class Insert(override val text: String) : DiffSpan
}

/**
 * Word-level diff (tokens = runs of whitespace or non-whitespace). LCS-based, deterministic.
 * Inputs whose LCS table would exceed the cell cap keep the common prefix and suffix and fall back to a whole
 * delete+insert for the middle (valid but not minimal).
 */
object DiffEngine {
    /** Compiled once: [diff] runs on the UI thread and must not rebuild the pattern on every call (#290). */
    private val TOKEN = Regex("\\s+|\\S+")

    fun tokenize(s: String): List<String> = TOKEN.findAll(s).map { it.value }.toList()

    /**
     * Largest LCS table (cells) [diff] builds. A long selection would otherwise allocate n*m ints on the
     * UI thread (2,000 words a side = ~64 MB; 10,000 = ~1.6 GB) and crash the keyboard with OutOfMemoryError.
     */
    private const val MAX_CELLS = 1_000_000L

    fun diff(old: String, new: String): List<DiffSpan> {
        val a = tokenize(old); val b = tokenize(new)
        val out = Spans()
        if (fits(a, b)) { lcs(a, b, out); return out.build() }
        // Too big: keep the common prefix and suffix, diff the middle if it fits, else replace the middle whole.
        var p = 0
        while (p < a.size && p < b.size && a[p] == b[p]) p++
        var q = 0
        while (q < a.size - p && q < b.size - p && a[a.size - 1 - q] == b[b.size - 1 - q]) q++
        val midA = a.subList(p, a.size - q); val midB = b.subList(p, b.size - q)
        for (k in 0 until p) out.add(DiffSpan.Equal(a[k]))
        if (fits(midA, midB)) lcs(midA, midB, out) else {
            midA.forEach { out.add(DiffSpan.Delete(it)) }
            midB.forEach { out.add(DiffSpan.Insert(it)) }
        }
        for (k in a.size - q until a.size) out.add(DiffSpan.Equal(a[k]))
        return out.build()
    }

    private fun fits(a: List<String>, b: List<String>) = (a.size + 1).toLong() * (b.size + 1) <= MAX_CELLS

    private fun lcs(a: List<String>, b: List<String>, out: Spans) {
        val n = a.size; val m = b.size
        val lcs = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0)
            lcs[i][j] = if (a[i] == b[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        var i = 0; var j = 0
        while (i < n && j < m) {
            when {
                a[i] == b[j] -> { out.add(DiffSpan.Equal(a[i])); i++; j++ }
                lcs[i + 1][j] >= lcs[i][j + 1] -> { out.add(DiffSpan.Delete(a[i])); i++ }
                else -> { out.add(DiffSpan.Insert(b[j])); j++ }
            }
        }
        while (i < n) out.add(DiffSpan.Delete(a[i++]))
        while (j < m) out.add(DiffSpan.Insert(b[j++]))
    }

    /** Merges adjacent spans of one kind; a builder per run keeps long runs linear, not quadratic. */
    private class Spans {
        private val out = mutableListOf<DiffSpan>()
        private var kind: Class<out DiffSpan>? = null
        private val run = StringBuilder()

        fun add(s: DiffSpan) {
            if (s.javaClass != kind) { flush(); kind = s.javaClass }
            run.append(s.text)
        }

        private fun flush() {
            when (kind) {
                DiffSpan.Equal::class.java -> out += DiffSpan.Equal(run.toString())
                DiffSpan.Delete::class.java -> out += DiffSpan.Delete(run.toString())
                DiffSpan.Insert::class.java -> out += DiffSpan.Insert(run.toString())
            }
            run.setLength(0)
        }

        fun build(): List<DiffSpan> { flush(); kind = null; return out }
    }

    fun applyNew(spans: List<DiffSpan>): String = spans.filter { it !is DiffSpan.Delete }.joinToString("") { it.text }
    fun applyOld(spans: List<DiffSpan>): String = spans.filter { it !is DiffSpan.Insert }.joinToString("") { it.text }
}
