package dev.lattice.edge.ui

import dev.lattice.edge.memory.ReactionEffect

/**
 * What each reaction effect does, as plain callbacks, so [dispatchReactionEffects] is testable
 * without Compose. [pin] and [propose] get the reply text as it was when Chi tapped.
 */
class ReactionEffectHandlers(
    val retry: (messageId: Long) -> Unit,
    val explain: (messageId: Long) -> Unit,
    val pin: (messageId: Long, replyText: String) -> Unit,
    val propose: (messageId: Long, replyText: String) -> Unit,
    /** A short line for Chi under the reaction row ("Nothing to pin."). */
    val note: (String) -> Unit,
)

/**
 * Runs [effects] for the reply [messageId]. [replyText] is the reply read from its row at the tap,
 * before any effect ran. Precedence: Pin and Propose memory run first, with that text; Retry and
 * Explain run after them. Retry and Explain only add new rows, so even when they fire in the same
 * tap set, Pin and Propose never see a regenerated reply. SIGNAL does nothing.
 */
fun dispatchReactionEffects(
    messageId: Long,
    replyText: String?,
    effects: List<ReactionEffect>,
    handlers: ReactionEffectHandlers,
) {
    val ordered = effects.distinct().sortedBy { if (it == ReactionEffect.PIN || it == ReactionEffect.PROPOSE_MEMORY) 0 else 1 }
    for (effect in ordered) {
        when (effect) {
            ReactionEffect.SIGNAL -> Unit
            ReactionEffect.PIN ->
                if (replyText.isNullOrBlank()) handlers.note("Nothing to pin.") else handlers.pin(messageId, replyText)
            ReactionEffect.PROPOSE_MEMORY ->
                if (replyText.isNullOrBlank()) handlers.note("Nothing to propose.") else handlers.propose(messageId, replyText)
            ReactionEffect.RETRY -> handlers.retry(messageId)
            ReactionEffect.EXPLAIN -> handlers.explain(messageId)
        }
    }
}
