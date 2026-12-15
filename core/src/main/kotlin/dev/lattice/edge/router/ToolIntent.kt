package dev.lattice.edge.router

/** Cheap keyword check for "this message probably needs an on-device tool". */
object ToolIntent {
    private val pattern = Regex(
        "\\b(time|clock|date|today|battery|charg\\w*|timer|countdown|alarm|remind\\w*|" +
            "remember|recall|note|notes|open|url|link|website|https?|" +
            "search\\w*|lookup|look\\s+up|fetch|browse)\\b",
        RegexOption.IGNORE_CASE,
    )

    fun matches(text: String): Boolean = pattern.containsMatchIn(text)
}
