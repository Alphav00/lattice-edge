package dev.lattice.edge.overlay

import android.content.Context
import dev.lattice.edge.graph
import dev.lattice.edge.ime.SCREEN_RULE_ACTION
import dev.lattice.edge.ime.data.ImeDatabase
import dev.lattice.edge.ime.data.CloudRuleEntity
import dev.lattice.edge.ime.data.toCloudRule
import dev.lattice.edge.screen.ScreenCloud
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

/** The panel's per-app "screen to Open WebUI" switch (#123 cloud slice): which app, and whether its rule is on. */
data class ScreenCloudRow(val hostPackage: String, val appName: String, val allowed: Boolean)

/**
 * The overlay's side of screen context (#123). [prepare] runs once per ask, at send time, and only when the
 * setting is on: it reads the screen of the app behind the panel (off the main thread), redacts it and decides
 * whether the cloud may see it: only a per-app SCREEN rule can say yes, and never while Private mode is on.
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

    /**
     * The cloud switch row for the app behind the panel, or null when none is offered: the setting is off, the
     * guard is off, Private mode is on, or the app's screen is never read (never-AI, deny list, this app).
     * Reads the app's package and label only, never its text.
     */
    suspend fun cloudRow(): ScreenCloudRow? {
        if (!enabled) return null
        val port = ScreenGuard.snapshots ?: return null
        val host = withContext(Dispatchers.Default) { runCatching { port.host() }.getOrNull() } ?: return null
        val s = ctx.graph.settings.snapshot()
        val deny = s.screenDenyList?.let { ScreenDenyList.parse(it) } ?: ScreenDenyList.DEFAULT
        val (neverAi, rules) = withContext(Dispatchers.IO) {
            val dao = ImeDatabase.get(ctx).dao()
            dao.neverAi().toSet() to dao.cloudRules().map { it.toCloudRule() }
        }
        if (!ScreenCloud.offerable(host, neverAi, ctx.packageName, deny, s.privateMode)) return null
        val pkg = host.hostPackage.trim()
        val name = host.appLabel?.takeIf { it.isNotBlank() } ?: pkg
        return ScreenCloudRow(pkg, name, ScreenCloud.isAllowed(rules, pkg))
    }

    /** Stores the per-app SCREEN rule for [pkg]: the same row the keyboard's per-app switches write. */
    suspend fun setCloud(pkg: String, allowed: Boolean) = withContext(Dispatchers.IO) {
        ImeDatabase.get(ctx).dao().upsertRule(
            CloudRuleEntity(ScreenCloud.ruleId(pkg), pkg, SCREEN_RULE_ACTION, allowed, System.currentTimeMillis()),
        )
    }

}

/**
 * The privacy rules for one screen snapshot, shared by the overlay's ask and the assist gesture (#152):
 * redaction, the never-AI and deny lists, and the per-app SCREEN rule for the cloud (never in Private mode).
 */
internal suspend fun screenAsk(ctx: Context, snap: ScreenSnapshot): ScreenAsk {
    val s = ctx.graph.settings.snapshot()
    val (neverAi, rules) = withContext(Dispatchers.IO) {
        val dao = ImeDatabase.get(ctx).dao()
        dao.neverAi().toSet() to dao.cloudRules().map { it.toCloudRule() }
    }
    val deny = s.screenDenyList?.let { ScreenDenyList.parse(it) } ?: ScreenDenyList.DEFAULT
    return when (val p = ScreenTurn.prepare(snap, neverAi, ctx.packageName, deny, rules, s.privateMode)) {
        is ScreenPrep.Refused -> ScreenAsk(null, refusedStatus(p.reason))
        is ScreenPrep.Ready -> {
            if (p.blocks.local.isEmpty) ScreenAsk(null, "Nothing readable on this screen.", pictureAllowed = true, host = snap.hostPackage)
            else {
                val app = snap.appLabel?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                ScreenAsk(p.blocks, "Using this screen$app. " + if (p.blocks.cloudAllowed) "May go to Open WebUI." else "On-device.", pictureAllowed = true, host = snap.hostPackage)
            }
        }
    }
}

private fun refusedStatus(r: ScreenRefusal): String = when (r) {
    ScreenRefusal.NEVER_AI, ScreenRefusal.DENY_LIST -> "Screen context is off for this app."
    ScreenRefusal.SENSITIVE_FIELD -> "Screen context is off while a sensitive field is open."
    ScreenRefusal.NO_HOST, ScreenRefusal.OWN_APP -> "Screen context unavailable here."
}
