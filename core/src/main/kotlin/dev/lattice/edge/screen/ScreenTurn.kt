package dev.lattice.edge.screen

import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.router.RouteRequest

/** The outcome of preparing a screen snapshot for one ask. */
sealed interface ScreenPrep {
    /** [blocks] go on the request. [dropped] and [masked] count nodes, for the debug words. */
    data class Ready(val blocks: ScreenContextBlocks, val dropped: Int, val masked: Int) : ScreenPrep
    data class Refused(val reason: ScreenRefusal) : ScreenPrep
}

/**
 * The caller side of the screen-context privacy rule (#123): redacts the snapshot and renders the blocks.
 * Screen text never leaves the phone: a screen turn is private and gets no off-device tool (the Router checks again).
 */
object ScreenTurn {
    fun prepare(
        snapshot: ScreenSnapshot,
        neverAi: Set<String>,
        ownPackage: String,
        denyList: Set<String>,
        maxCharsLocal: Int = ScreenContext.LOCAL_MAX_CHARS,
    ): ScreenPrep {
        val red = when (val r = ScreenRedactor.redact(snapshot, neverAi, ownPackage, denyList)) {
            is ScreenRedaction.Refused -> return ScreenPrep.Refused(r.reason)
            is ScreenRedaction.Ok -> r
        }
        return ScreenPrep.Ready(ScreenContext.blocks(red.snapshot, maxCharsLocal), red.dropped, red.masked)
    }

    /**
     * [req] with [blocks] attached. A screen turn is private, so it stays on the phone. Tools are off on a
     * screen turn (screen text is data, never a command) and it is not stored as a chat.
     */
    fun attach(req: RouteRequest, blocks: ScreenContextBlocks): RouteRequest = req.copy(
        // Scale the screen block to the turn's window (#483): the reduced rung keeps at most 2,400 chars.
        screen = if (req.contextTokens != null && req.contextTokens <= ContextBudget.REDUCED_WINDOW_TOKENS) {
            blocks.capped(ScreenContext.REDUCED_MAX_CHARS)
        } else blocks,
        private = true,
        toolsEnabled = false,
        ephemeral = true,
    )
}
