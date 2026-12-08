package dev.lattice.edge.avatar

/**
 * The avatar companion's display name (#108). The user names it in Status; every label that used to
 * say "Val" reads it from here. Pure, so the rules are tested on the JVM.
 */
object CompanionName {
    /** Name used until the user picks one, and whenever the stored name is blank. */
    const val DEFAULT = "Val"

    /** Longest name kept, in characters; longer input is cut. Short enough for "Hide <name>" on a pill. */
    const val MAX_LENGTH = 24

    /**
     * Stored or typed text to the name shown: control characters (newlines, tabs, bidi overrides
     * and other format characters except the zero-width joiners) are dropped, runs of spaces become one, the ends are trimmed,
     * the result is cut to [MAX_LENGTH] without splitting a surrogate pair, and blank becomes [DEFAULT].
     */
    fun normalize(raw: String?): String {
        if (raw == null) return DEFAULT
        val cleaned = buildString {
            for (c in raw) {
                when {
                    c.isWhitespace() -> append(' ')
                    // Zero-width joiners hold emoji sequences and some scripts together: keep them.
                    c == '\u200C' || c == '\u200D' -> append(c)
                    Character.getType(c).let { it == Character.CONTROL.toInt() || it == Character.FORMAT.toInt() } -> Unit
                    else -> append(c)
                }
            }
        }.replace(Regex(" +"), " ").trim()
        // Joiners alone draw nothing: a name needs at least one visible character.
        if (cleaned.all { it == ' ' || it == '\u200C' || it == '\u200D' }) return DEFAULT
        if (cleaned.length <= MAX_LENGTH) return cleaned
        var end = MAX_LENGTH
        if (Character.isHighSurrogate(cleaned[end - 1])) end--
        return cleaned.substring(0, end).trimEnd()
    }
}
