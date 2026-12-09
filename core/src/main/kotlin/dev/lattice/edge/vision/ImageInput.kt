package dev.lattice.edge.vision

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role

/** Whether the loaded on-device model file can take images (#149). Decided on the phone, never guessed here. */
sealed interface VisionSupport {
    data object Supported : VisionSupport
    /** The file has no vision encoder or the backend cannot run it; [reason] is for the notice. */
    data class NoVision(val reason: String) : VisionSupport
    /** Not probed yet: the first image attempt finds out. */
    data object Unknown : VisionSupport
}

/** What to do with a turn that carries images, given [VisionSupport]. */
sealed interface ImageGate {
    data object Allowed : ImageGate

    /**
     * The turn cannot run with its images. Show [notice] and offer "send text only": [textOnly] is the same
     * history with the images taken off the last USER message, ready to send as is.
     */
    data class Blocked(val notice: String, val textOnly: List<ChatMsg>) : ImageGate
}

/**
 * Image rules for chat turns (#149). Images never go to a cloud engine: the Router lists only Gemma for an
 * image turn and ChatRepository must not hand attachments to any other engine. Older images are not replayed.
 */
object ImageInput {
    /** What an older image becomes when a later turn replays the history. */
    const val OMITTED = "[image omitted]"

    /** True when the newest USER message carries an image. */
    fun isImageTurn(history: List<ChatMsg>): Boolean =
        history.lastOrNull { it.role == Role.USER }?.let { it.imageCount > 0 } == true

    /**
     * [history] with the images of every message but the newest USER message replaced by [OMITTED] text.
     * Unchanged when no older message has one.
     */
    fun replay(history: List<ChatMsg>): List<ChatMsg> {
        val lastUser = history.indexOfLast { it.role == Role.USER }
        if (history.withIndex().none { (i, m) -> i != lastUser && m.attachments.isNotEmpty() }) return history
        return history.mapIndexed { i, m ->
            if (i == lastUser || m.attachments.isEmpty()) m
            else m.copy(
                content = if (m.content.isBlank()) OMITTED else m.content + "\n" + OMITTED,
                attachments = emptyList(),
            )
        }
    }

    /** [history] with the images taken off the newest USER message (the "send text only" path). */
    fun textOnly(history: List<ChatMsg>): List<ChatMsg> {
        val lastUser = history.indexOfLast { it.role == Role.USER }
        return history.mapIndexed { i, m -> if (i == lastUser && m.attachments.isNotEmpty()) m.copy(attachments = emptyList()) else m }
    }

    /** Whether an image turn may run on a file with [support]. A turn without images is always allowed. */
    fun gate(history: List<ChatMsg>, support: VisionSupport): ImageGate {
        if (!isImageTurn(history) || support !is VisionSupport.NoVision) return ImageGate.Allowed
        return ImageGate.Blocked(
            notice = "This model file cannot read images (${support.reason}). Send the text only, or pick a model with vision.",
            textOnly = textOnly(history),
        )
    }
}
