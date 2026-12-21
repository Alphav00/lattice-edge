package dev.lattice.edge.router

import dev.lattice.edge.model.ChatEvent

/**
 * How a finished assistant reply is saved. An error row is shown but never sent back to a model
 * as history, so a reply that did not finish must be an error row: whatever text arrived stays
 * visible, followed by [note], and the model never sees it as a complete answer.
 */
data class StoredReply(
    val text: String,
    val note: String?,
    /**
     * The reply answers a turn that must stay on the phone (screen text or an image): its stored row
     * carries the "on-device only" mark (LocalOnlyRows.taints). A remote voice never reads it aloud.
     */
    val onDeviceOnly: Boolean = false,
) {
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
class ReplyTracker(
    /** True on a screen turn (#123): an engine's error text may echo the prompt, so it is replaced by a fixed line. */
    private val hideErrorText: Boolean = false,
) {
    // Tokens are appended to a builder, and the String is made only when [text] is read: adding to a String
    // copied the whole reply on every token, which grew with the square of the reply length (hardening r1).
    private val builder = StringBuilder()
    private var cached: String? = ""

    /** The reply so far; built once per change, however often it is read. */
    val text: String get() = cached ?: builder.toString().also { cached = it }
    private var error: String? = null
    private var done = false

    fun on(ev: RouterEvent) {
        when (ev) {
            is RouterEvent.Started -> Unit
            is RouterEvent.FellBack -> { builder.setLength(0); cached = "" }
            is RouterEvent.ContextTrimmed -> Unit
            is RouterEvent.Event -> when (val e = ev.event) {
                is ChatEvent.Token -> if (e.text.isNotEmpty()) { builder.append(e.text); cached = null }
                is ChatEvent.Error -> error = if (hideErrorText) HIDDEN_ERROR else e.message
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
        val err = error ?: thrown?.let { if (hideErrorText) HIDDEN_ERROR else it }
        return when {
            cancelled && !done -> StoredReply(text, if (text.isBlank()) "[error] Cancelled" else "[stopped]")
            err != null -> StoredReply(text, "[error] $err")
            text.isBlank() -> StoredReply(text, "[error] no reply")
            else -> StoredReply(text, null)
        }
    }

    companion object {
        const val HIDDEN_ERROR = "engine error (details hidden on a screen turn)"
    }
}
