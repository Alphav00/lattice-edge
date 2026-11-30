package dev.lattice.edge.ime

sealed interface DiffSpan {
    val text: String
    data class Equal(override val text: String) : DiffSpan
    data class Delete(override val text: String) : DiffSpan
    data class Insert(override val text: String) : DiffSpan
}

/** Word-level diff (tokens = runs of whitespace or non-whitespace). LCS-based, deterministic. */
object DiffEngine {
    fun tokenize(s: String): List<String> = Regex("\\s+|\\S+").findAll(s).map { it.value }.toList()

    fun diff(old: String, new: String): List<DiffSpan> {
        val a = tokenize(old); val b = tokenize(new)
        val n = a.size; val m = b.size
        val lcs = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0)
            lcs[i][j] = if (a[i] == b[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        val out = mutableListOf<DiffSpan>()
        fun add(s: DiffSpan) {
            val last = out.lastOrNull()
            if (last != null && last::class == s::class) out[out.lastIndex] = when (s) {
                is DiffSpan.Equal -> DiffSpan.Equal(last.text + s.text)
                is DiffSpan.Delete -> DiffSpan.Delete(last.text + s.text)
                is DiffSpan.Insert -> DiffSpan.Insert(last.text + s.text)
            } else out += s
        }
        var i = 0; var j = 0
        while (i < n && j < m) {
            when {
                a[i] == b[j] -> { add(DiffSpan.Equal(a[i])); i++; j++ }
                lcs[i + 1][j] >= lcs[i][j + 1] -> { add(DiffSpan.Delete(a[i])); i++ }
                else -> { add(DiffSpan.Insert(b[j])); j++ }
            }
        }
        while (i < n) add(DiffSpan.Delete(a[i++]))
        while (j < m) add(DiffSpan.Insert(b[j++]))
        return out
    }

    fun applyNew(spans: List<DiffSpan>): String = spans.filter { it !is DiffSpan.Delete }.joinToString("") { it.text }
    fun applyOld(spans: List<DiffSpan>): String = spans.filter { it !is DiffSpan.Insert }.joinToString("") { it.text }
}
