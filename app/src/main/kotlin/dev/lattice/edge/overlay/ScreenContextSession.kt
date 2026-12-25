package dev.lattice.edge.overlay

import android.content.Context
import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.graph
import dev.lattice.edge.ime.data.ImeDatabase
import dev.lattice.edge.screen.ScreenContext
import dev.lattice.edge.screen.ScreenContextBlocks
import dev.lattice.edge.screen.ScreenDenyList
import dev.lattice.edge.screen.ScreenPrep
import dev.lattice.edge.screen.ScreenRefusal
import dev.lattice.edge.screen.ScreenSnapshot
import dev.lattice.edge.screen.ScreenTurn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What the overlay does with the screen for one ask. [blocks] is null when nothing goes with the question.
 * [pictureAllowed] is true only when the screen's privacy rules let it be read at all ([screenAsk] said
 * Ready): only then may a screenshot from the assist gesture be described and added (ScreenPicture).
 */
class ScreenAsk(
    val blocks: ScreenContextBlocks?,
    val status: String?,
    val pictureAllowed: Boolean = false,
    /** The app the screen came from, for a Ready screen only (form filling checks it is still the same app). */
    val host: String? = null,
)

/**
 * The overlay's side of screen context (#123). [prepare] runs once per ask, at send time, and only when the
 * setting is on: it reads the screen of the app behind the panel (off the main thread), redacts it and decides
 * whether the screen may be read at all. Screen text stays on the phone.
 * The snapshot is never kept: it lives in this call and in the ask's request, and is never stored.
 */
class ScreenContextSession(private val ctx: Context, private val scope: CoroutineScope) {
    @Volatile private var enabled = false
    private var job: Job? = null

    fun start() {
        job?.cancel()
        job = scope.launch {
            ctx.graph.settings.flow.map { it.screenContextEnabled }.distinctUntilChanged().collect { enabled = it }
        }
    }

    fun stop() { job?.cancel(); job = null; enabled = false }

    /** Reads the screen behind the panel, off the main thread. Null when the screen guard cannot give a snapshot. */
    private suspend fun capture(): ScreenSnapshot? {
        val port = ScreenGuard.snapshots ?: return null
        return withContext(Dispatchers.Default) { runCatching { port.snapshot() }.getOrNull() }
    }

    /** The blocks for this ask, read now, with the one-line status for the panel. */
    suspend fun prepare(): ScreenAsk {
        if (!enabled) return ScreenAsk(null, null)
        val snap = capture() ?: return ScreenAsk(null, "Screen context unavailable. Turn on the screen guard in Accessibility.")
        return screenAsk(ctx, snap)
    }

}

/**
 * The privacy rules for one screen snapshot, shared by the overlay's ask and the assist gesture (#152):
 * redaction, the never-AI and deny lists, Screen text stays on the phone.
 */
internal suspend fun screenAsk(ctx: Context, snap: ScreenSnapshot): ScreenAsk {
    val s = ctx.graph.settings.snapshot()
    val neverAi = withContext(Dispatchers.IO) { ImeDatabase.get(ctx).dao().neverAi().toSet() }
    val deny = s.screenDenyList?.let { ScreenDenyList.parse(it) } ?: ScreenDenyList.DEFAULT
    val window = ContextBudget.effectiveWindow(s.genDefaults.contextTokens, ctx.graph.localWindowTokens)
    val maxCharsLocal = ScreenContext.localMaxChars(window)
    return when (val p = ScreenTurn.prepare(snap, neverAi, ctx.packageName, deny, maxCharsLocal)) {
        is ScreenPrep.Refused -> ScreenAsk(null, refusedStatus(p.reason))
        is ScreenPrep.Ready -> {
            if (p.blocks.local.isEmpty) ScreenAsk(null, "Nothing readable on this screen.", pictureAllowed = true, host = snap.hostPackage)
            else {
                val app = snap.appLabel?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                ScreenAsk(p.blocks, "Using this screen$app. On-device.", pictureAllowed = true, host = snap.hostPackage)
            }
        }
    }
}

private fun refusedStatus(r: ScreenRefusal): String = when (r) {
    ScreenRefusal.NEVER_AI, ScreenRefusal.DENY_LIST -> "Screen context is off for this app."
    ScreenRefusal.SENSITIVE_FIELD -> "Screen context is off while a sensitive field is open."
    ScreenRefusal.NO_HOST, ScreenRefusal.OWN_APP -> "Screen context unavailable here."
}
