package dev.lattice.edge.screen

import dev.lattice.edge.ime.CloudRule
import dev.lattice.edge.ime.ImeAction
import dev.lattice.edge.ime.ImeRouterPolicy
import dev.lattice.edge.router.RouteRequest

/** The outcome of preparing a screen snapshot for one ask. */
sealed interface ScreenPrep {
    /** [blocks] go on the request. [dropped] and [masked] count nodes, for the debug words. */
    data class Ready(val blocks: ScreenContextBlocks, val dropped: Int, val masked: Int) : ScreenPrep
    data class Refused(val reason: ScreenRefusal) : ScreenPrep
}

/**
 * The caller side of the screen-context privacy rule (#123); the Router enforces the same rule again.
 * Redacts the snapshot, asks the per-app SCREEN rule whether the cloud may see it (never when Private
 * mode is on; allow-everywhere and `*` rules do not count), and renders the blocks.
 */
object ScreenTurn {
    fun prepare(
        snapshot: ScreenSnapshot,
        neverAi: Set<String>,
        ownPackage: String,
        denyList: Set<String>,
        rules: List<CloudRule>,
        privateMode: Boolean,
    ): ScreenPrep {
        val red = when (val r = ScreenRedactor.redact(snapshot, neverAi, ownPackage, denyList)) {
            is ScreenRedaction.Refused -> return ScreenPrep.Refused(r.reason)
            is ScreenRedaction.Ok -> r
        }
        // The host package is known here: a null one was refused above.
        val host = red.snapshot.hostPackage.orEmpty()
        val cloud = ImeRouterPolicy.cloudAllowed(rules, host, ImeAction.Screen, privateMode = privateMode)
        return ScreenPrep.Ready(ScreenContext.blocks(red.snapshot, cloud), red.dropped, red.masked)
    }

    /**
     * [req] with [blocks] attached. A turn whose screen text may not leave the phone is made private, so
     * it stays on-device whatever else asked for the cloud. Tools are off on a screen turn (screen text is
     * data, never a command) and Open WebUI keeps no chat record of it.
     */
    fun attach(req: RouteRequest, blocks: ScreenContextBlocks): RouteRequest = req.copy(
        screen = blocks,
        private = req.private || !blocks.cloudAllowed,
        toolsEnabled = false,
        ephemeral = true,
    )
}
