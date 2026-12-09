package dev.lattice.edge.overlay

import android.content.Context
import dev.lattice.edge.graph
import dev.lattice.edge.ime.CloudRule
import dev.lattice.edge.ime.data.ImeDatabase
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

/** What the overlay does with the screen for one ask. [blocks] is null when nothing goes with the question. */
class ScreenAsk(val blocks: ScreenContextBlocks?, val status: String?)

/**
 * The overlay's side of screen context (#123). [capture] runs at the tap that opens the panel, while the host
 * app is still in front, and only when the setting is on. The snapshot stays in memory until [clear] (the
 * panel closes); it is never stored. [prepare] redacts it and decides, per ask, whether the cloud may see
 * it: only a per-app SCREEN rule can say yes, and never while Private mode is on.
 */
class ScreenContextSession(private val ctx: Context, private val scope: CoroutineScope) {
    @Volatile private var enabled = false
    private var job: Job? = null
    private var snapshot: ScreenSnapshot? = null
    private var unavailable = false

    fun start() {
        job?.cancel()
        job = scope.launch {
            ctx.graph.settings.flow.map { it.screenContextEnabled }.distinctUntilChanged().collect {
                enabled = it
                if (!it) clear()
            }
        }
    }

    fun stop() { job?.cancel(); job = null; clear() }

    fun clear() { snapshot = null; unavailable = false }

    /** Reads the screen in front. Call before the panel opens. Does nothing while the setting is off. */
    fun capture() {
        clear()
        if (!enabled) return
        val port = ScreenGuard.snapshots
        val snap = port?.let { runCatching { it.snapshot() }.getOrNull() }
        if (snap == null) unavailable = true else snapshot = snap
    }

    /** The blocks for the next ask, with the one-line status for the panel. */
    suspend fun prepare(): ScreenAsk {
        if (!enabled) return ScreenAsk(null, null)
        val snap = snapshot ?: return ScreenAsk(null, if (unavailable) "Screen context unavailable. Turn on the screen guard in Accessibility." else null)
        val s = ctx.graph.settings.snapshot()
        val (neverAi, rules) = withContext(Dispatchers.IO) {
            val dao = ImeDatabase.get(ctx).dao()
            dao.neverAi().toSet() to dao.cloudRules().map { CloudRule(it.hostPackage, it.action, it.enabled) }
        }
        val deny = s.screenDenyList?.let { ScreenDenyList.parse(it) } ?: ScreenDenyList.DEFAULT
        return when (val p = ScreenTurn.prepare(snap, neverAi, ctx.packageName, deny, rules, s.privateMode)) {
            is ScreenPrep.Refused -> ScreenAsk(null, refusedStatus(p.reason))
            is ScreenPrep.Ready -> {
                if (p.blocks.local.isEmpty) ScreenAsk(null, "Nothing readable on this screen.")
                else {
                    val app = snap.appLabel?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                    ScreenAsk(p.blocks, "Using this screen$app. " + if (p.blocks.cloudAllowed) "May go to Open WebUI." else "On-device.")
                }
            }
        }
    }

    private fun refusedStatus(r: ScreenRefusal): String = when (r) {
        ScreenRefusal.NEVER_AI, ScreenRefusal.DENY_LIST -> "Screen context is off for this app."
        ScreenRefusal.SENSITIVE_FIELD -> "Screen context is off while a sensitive field is open."
        ScreenRefusal.NO_HOST, ScreenRefusal.OWN_APP -> "Screen context unavailable here."
    }
}
