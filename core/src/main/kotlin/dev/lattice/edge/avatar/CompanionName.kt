package dev.lattice.edge.avatar

/**
 * The avatar companion's display name (#108). The user names it in Status; every label that used to
 * say "Val" reads it from here. HexCore mode defaults to "pHi" while other modes retain "Val".
 * Pure, so the rules are tested on the JVM.
 */
object CompanionName {
    /** Name used until the user picks one for non-HexCore modes, and whenever normalized blank. */
    const val DEFAULT = "Val"

    /** Default companion name when [AvatarMode.HEXCORE] is active and no custom name is set. */
    const val HEXCORE_DEFAULT = "pHi"

    /** Longest name kept, in characters; longer input is cut. Short enough for "Hide <name>" on a pill. */
    const val MAX_LENGTH = 24

    /** Default name for the given avatar mode. */
    fun defaultFor(isHexCore: Boolean): String = if (isHexCore) HEXCORE_DEFAULT else DEFAULT

    /** Resolves a stored (possibly null/blank) name for the active avatar mode. */
    fun resolve(stored: String?, isHexCore: Boolean): String {
        if (stored.isNullOrBlank()) return defaultFor(isHexCore)
        val cleaned = normalizeOrNull(stored)
        return cleaned ?: defaultFor(isHexCore)
    }

    /**
     * Stored or typed text to the name shown: control characters (newlines, tabs, bidi overrides
     * and other format characters except the zero-width joiners) are dropped, runs of spaces become one, the ends are trimmed,
     * the result is cut to [MAX_LENGTH] without splitting a surrogate pair, and blank becomes [DEFAULT].
     */
    fun normalize(raw: String?): String = normalizeOrNull(raw) ?: DEFAULT

    private fun normalizeOrNull(raw: String?): String? {
        if (raw == null) return null
        val cleaned = buildString {
            for ((i, c) in raw.withIndex()) {
                when {
                    c.isWhitespace() -> append(' ')
                    // Zero-width joiners hold emoji sequences and some scripts together: keep them.
                    c == '\u200C' || c == '\u200D' -> append(c)
                    // Half a surrogate pair (e.g. from a cut paste) draws as a box: drop it.
                    c.isHighSurrogate() -> if (i + 1 < raw.length && raw[i + 1].isLowSurrogate()) append(c)
                    c.isLowSurrogate() -> if (i > 0 && raw[i - 1].isHighSurrogate()) append(c)
                    Character.getType(c).let { it == Character.CONTROL.toInt() || it == Character.FORMAT.toInt() } -> Unit
                    else -> append(c)
                }
            }
        }.replace(Regex(" +"), " ").trim()
        var name = cleaned
        if (name.length > MAX_LENGTH) {
            var end = MAX_LENGTH
            if (Character.isHighSurrogate(name[end - 1])) end--
            name = name.substring(0, end)
        }
        // A cut can leave a dangling joiner or space at the end.
        name = name.trimEnd { it == ' ' || it == '\u200C' || it == '\u200D' }
        // Joiners alone draw nothing: a name needs at least one visible character.
        if (name.all { it == ' ' || it == '\u200C' || it == '\u200D' }) return null
        return name
    }
}
