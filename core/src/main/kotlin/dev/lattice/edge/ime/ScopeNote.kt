package dev.lattice.edge.ime

/** The one short line that says how much of the field a run rewrites. Lengths only, never text (#94). */
object ScopeNote {
    fun line(sourceChars: Int, fieldChars: Int?, wholeField: Boolean, selection: Boolean): String = when {
        selection -> "Rewriting your selection ($sourceChars characters)"
        wholeField -> "Rewriting the whole message"
        fieldChars != null -> "Rewriting $sourceChars of $fieldChars characters"
        else -> "Rewriting $sourceChars characters"
    }
}
