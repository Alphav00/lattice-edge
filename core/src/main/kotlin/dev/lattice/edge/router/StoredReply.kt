package dev.lattice.edge.router

import dev.lattice.edge.model.ChatEvent

/**
 * How a finished assistant reply is saved. An error row is shown but never sent back to a model
 * as history, so a reply that did not finish must be an error row: whatever text arrived stays
 * visible, followed by [note], and the model never sees it as a complete answer.
 */
data class StoredReply(val text: String, val note: String?) {
    val isError: Boolean get() = note != null

    /** What the chat row shows. */
    val content: String
        get() = when {
            note == null -> text
            text.isBlank() -> note
            else -> "${text.trimEnd()}\n\n$note"
        }

    /** [content] shortened to about [max] characters, always keeping the note visible. */
    fun preview(max: Int): String = when {
        content.length <= max || note == null -> content.take(max)
        text.isBlank() || note.length + 3 >= max -> note.take(max)
        else -> text.trimEnd().take((max - note.length - 3).coerceAtLeast(0)) + "…\n\n" + note
    }
}

/**
 * Folds a reply's router events into its text and error. On a fallback the earlier engine's
 * text is dropped, so only the engine that answers counts.
 */
class ReplyTracker {
    var text: String = ""
        private set
    private var error: String? = null
    private var done = false

    fun on(ev: RouterEvent) {
        when (ev) {
            is RouterEvent.Started -> Unit
            is RouterEvent.FellBack -> text = ""
            is RouterEvent.ContextTrimmed -> Unit
            is RouterEvent.Event -> when (val e = ev.event) {
                is ChatEvent.Token -> text += e.text
                is ChatEvent.Error -> error = e.message
                ChatEvent.Done -> done = true
                else -> Unit
            }
        }
    }

    /**
     * [thrown]: the message of an exception that ended the run. [cancelled]: the run was
     * cancelled (the notification's Stop, or the system ending the service), which cuts the reply
     * short just like an error.
     */
    fun finish(thrown: String? = null, cancelled: Boolean = false): StoredReply {
        val err = error ?: thrown
        return when {
            cancelled && !done -> StoredReply(text, if (text.isBlank()) "[error] Cancelled" else "[stopped]")
            err != null -> StoredReply(text, "[error] $err")
            text.isBlank() -> StoredReply(text, "[error] no reply")
            else -> StoredReply(text, null)
        }
    }
}
