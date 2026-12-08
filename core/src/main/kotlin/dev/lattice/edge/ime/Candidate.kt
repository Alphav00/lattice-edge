package dev.lattice.edge.ime

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.router.RouterEvent

/**
 * One diff-deck candidate as it streams (spec 3.4). Apply may use it only once [done]:
 * a candidate whose engine failed, was cancelled or fell back stays not done, and so does one
 * that finished blank (Apply would erase the user's text).
 * [error] is the engine error of this candidate's own run, so Apply can name the right cause (#83).
 */
data class Candidate(val text: String = "", val done: Boolean = false, val error: String? = null) {
    /** Folds one Router event in. A fallback restarts the text, because the next engine answers from scratch. */
    fun on(ev: RouterEvent): Candidate = when (ev) {
        is RouterEvent.Started -> this
        is RouterEvent.FellBack -> Candidate()
        is RouterEvent.Event -> when (val e = ev.event) {
            is ChatEvent.Token -> copy(text = stripLeadingBlankLines(text + e.text))
            is ChatEvent.Done -> copy(done = text.isNotBlank())
            is ChatEvent.Error -> copy(error = e.message)
            else -> this
        }
    }

    companion object {
        /**
         * Drops blank lines (and the spaces before the first real line's start of line) from the front.
         * A reply that is still all whitespace is returned unchanged so the blank check in [on] keeps working.
         * The first line keeps its own indentation.
         */
        fun stripLeadingBlankLines(s: String): String {
            val i = s.indexOfFirst { !it.isWhitespace() }
            if (i < 0) return s
            return s.substring(s.lastIndexOf('\n', i - 1) + 1)
        }
    }
}
