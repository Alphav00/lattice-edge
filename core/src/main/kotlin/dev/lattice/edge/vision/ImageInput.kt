package dev.lattice.edge.vision

import dev.lattice.edge.engine.ContextBudget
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
    data class Blocked(val notice: String, val textOnly: List<ChatMsg>, val cause: BlockCause = BlockCause.NO_VISION) : ImageGate
}

/** Why an image turn cannot run. */
enum class BlockCause { NO_VISION, TOO_MANY_IMAGES, OVER_BUDGET, NO_ENGINE }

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

    /**
     * The most images one message may carry. At [ContextBudget.IMAGE_TOKENS] (280) each, 4 images cost 1120
     * tokens: under half of the default 4096-token window's input budget (about 2867), which leaves room for
     * the system prompt and the question. A larger window does not raise it: more images only slow the encoder.
     */
    const val MAX_IMAGES_PER_MESSAGE = 4

    /** True when [m] holds an image: it carries attachments, or [replay] already turned them into [OMITTED]. */
    fun holdsImage(m: ChatMsg): Boolean =
        m.attachments.isNotEmpty() || m.content == OMITTED || m.content.endsWith("\n$OMITTED")

    /**
     * [history] as Open WebUI may see it: every USER row with an attachment is dropped together with the
     * replies that follow it up to the next USER row, and any reply tagged [ChatMsg.imageDerived] goes too.
     * SYSTEM rows stay. A reply to an image turn is built on the pixels, so it must not leave the phone either.
     */
    fun cloudSafe(history: List<ChatMsg>): List<ChatMsg> {
        var inImageGroup = false
        return history.filter { m ->
            when (m.role) {
                Role.USER -> { inImageGroup = m.attachments.isNotEmpty(); !inImageGroup }
                Role.SYSTEM -> true
                else -> !inImageGroup && !m.imageDerived
            }
        }
    }

    /**
     * Whether an image turn may run on a file with [support] inside [inputBudget] tokens (null: window unknown,
     * not checked). A turn without images is always allowed. Checked in order: no vision, too many images
     * ([MAX_IMAGES_PER_MESSAGE]), images that cannot fit the window next to a minimal question. Every refusal
     * carries the same history with the images taken off, for the "send text only" choice.
     */
    fun gate(history: List<ChatMsg>, support: VisionSupport, inputBudget: Int? = null): ImageGate {
        if (!isImageTurn(history)) return ImageGate.Allowed
        val count = history.last { it.role == Role.USER }.imageCount
        if (support is VisionSupport.NoVision) {
            return ImageGate.Blocked(
                notice = "This model file cannot read images (${support.reason}). Send the text only, or pick a model with vision.",
                textOnly = textOnly(history),
            )
        }
        if (count > MAX_IMAGES_PER_MESSAGE) {
            return ImageGate.Blocked(
                notice = "Too many images: $count attached, at most $MAX_IMAGES_PER_MESSAGE per message. Send the text only, or attach fewer.",
                textOnly = textOnly(history),
                cause = BlockCause.TOO_MANY_IMAGES,
            )
        }
        val need = count * ContextBudget.IMAGE_TOKENS + ContextBudget.MIN_USER_TOKENS + ContextBudget.MESSAGE_OVERHEAD
        if (inputBudget != null && need > inputBudget) {
            return ImageGate.Blocked(
                notice = "The images need about $need tokens but the model window has room for $inputBudget. Send the text only, or attach fewer.",
                textOnly = textOnly(history),
                cause = BlockCause.OVER_BUDGET,
            )
        }
        return ImageGate.Allowed
    }
}
