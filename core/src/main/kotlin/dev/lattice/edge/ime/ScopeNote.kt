package dev.lattice.edge.ime

/** The one short line that says how much of the field a run uses. Lengths only, never text (#94). */
object ScopeNote {
    /** [rewrite] is true only for actions that rewrite the text (see [PromptBuilder.isRewrite]); others say "Using". */
    fun line(sourceChars: Int, fieldChars: Int?, wholeField: Boolean, selection: Boolean, rewrite: Boolean): String {
        val verb = if (rewrite) "Rewriting" else "Using"
        return when {
            selection -> "$verb your selection ($sourceChars characters)"
            wholeField -> "$verb the whole message"
            fieldChars != null -> "$verb $sourceChars of $fieldChars characters"
            else -> "$verb $sourceChars characters"
        }
    }
}
