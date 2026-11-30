package dev.lattice.edge.router

/**
 * How a finished assistant reply is saved. An error row is shown but never sent back to a model
 * as history, so a reply that an engine error cut short must be an error row: its partial text
 * stays visible, followed by the error, and the model never sees it as a complete answer.
 * A reply the user stopped keeps its text as a normal row.
 */
data class StoredReply(val content: String, val isError: Boolean) {
    companion object {
        fun of(text: String, error: String?, cancelled: Boolean = false): StoredReply = when {
            text.isBlank() -> StoredReply("[error] ${error ?: "no reply"}", isError = true)
            error != null && !cancelled -> StoredReply("${text.trimEnd()}\n\n[error] $error", isError = true)
            else -> StoredReply(text, isError = false)
        }
    }
}
