package dev.lattice.edge.ime

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.router.RouterEvent

/**
 * One diff-deck candidate as it streams (spec 3.4). Apply may use it only once [done]:
 * a candidate whose engine failed, was cancelled or fell back stays not done, and so does one
 * that finished blank (Apply would erase the user's text).
 * [error] is the engine error of this candidate's own run, so Apply can name the right cause (#83).
 * A run whose source the Router had to cut ([RouterEvent.ContextTrimmed]) never becomes done either:
 * the engine saw only part of the text, and Apply would replace all of it.
 */
data class Candidate(val text: String = "", val done: Boolean = false, val error: String? = null) {
    /** Folds one Router event in. A fallback restarts the text, because the next engine answers from scratch. */
    fun on(ev: RouterEvent): Candidate = when (ev) {
        is RouterEvent.Started -> this
        is RouterEvent.FellBack -> Candidate()
        // ContextTrimmed can also fire when only the system prompt was cut and the source arrived whole.
        // The event does not say which, so blocking Apply is the safe choice either way.
        is RouterEvent.ContextTrimmed -> copy(error = TOO_LONG)
        is RouterEvent.Event -> when (val e = ev.event) {
            is ChatEvent.Token -> copy(text = stripLeadingBlankLines(text + e.text))
            is ChatEvent.Done -> copy(done = text.isNotBlank() && error == null)
            is ChatEvent.Error -> copy(error = e.message)
            else -> this
        }
    }

    companion object {
        /** Error of a run whose source was cut to fit the engine's context window. */
        const val TOO_LONG = "Text too long for this model; select less"

        /**
         * Removes leading blank lines: everything before the start of the first line that has a
         * non-whitespace character. That line keeps its own indentation. A string with no
         * non-whitespace character yet is returned unchanged, so the blank check in [on] still sees it.
         */
        fun stripLeadingBlankLines(s: String): String {
            val i = s.indexOfFirst { !it.isWhitespace() }
            if (i < 0) return s
            return s.substring(s.lastIndexOf('\n', i - 1) + 1)
        }
    }
}
