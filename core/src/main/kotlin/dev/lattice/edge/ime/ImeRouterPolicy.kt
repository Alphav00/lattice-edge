package dev.lattice.edge.ime

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.router.RouteRequest

/** Action key used by cloud rules (spec 4.3). */
sealed interface ImeAction {
    val key: String
    data class Refine(val a: RefineAction) : ImeAction { override val key get() = a.name }
    data object MacroRun : ImeAction { override val key = "MACRO" }
    data object ToneLength : ImeAction { override val key = "TONE_LENGTH" }
    data object Translate : ImeAction { override val key = "TRANSLATE" }
    data class Saved(val id: String) : ImeAction { override val key get() = "SAVED:$id" }
}

data class CloudRule(val hostPackage: String, val action: String, val enabled: Boolean)

/**
 * Which engine the user asked the keyboard to use (spec G3). [DEVICE] is the default.
 * Choosing [OWUI] never opens the cloud by itself: the permission gate below decides.
 */
enum class KeyboardEngine(val logWord: String) {
    DEVICE("device"), OWUI("owui");

    companion object {
        /** Anything unknown or missing decodes to [DEVICE]. */
        fun decode(s: String?): KeyboardEngine = entries.firstOrNull { it.name == s } ?: DEVICE
    }
}

/** Wraps the :core Router: tools always off; private unless a cloud rule allows (default deny). */
object ImeRouterPolicy {
    /**
     * Default deny. Cloud is allowed only when a saved prompt (if one is used) allows it AND either
     * [allowEverywhere] (one stored flag, off by default) is on or a rule matches the host package
     * (or `*`) and the action. The saved prompt's own `allowCloud = false` beats the flag.
     */
    fun cloudAllowed(
        rules: List<CloudRule>,
        pkg: String,
        action: ImeAction,
        savedAllowsCloud: Boolean = true,
        allowEverywhere: Boolean = false,
    ): Boolean {
        if (!savedAllowsCloud) return false
        if (allowEverywhere) return true
        return rules.any { it.enabled && it.action == action.key && (it.hostPackage == pkg || it.hostPackage == "*") }
    }

    /** True when some cloud permission is open for [pkg]: the flag, or any enabled rule for it (or `*`). Used to decide whether to contact the server for a model list. */
    fun cloudOpenFor(rules: List<CloudRule>, pkg: String, allowEverywhere: Boolean): Boolean =
        allowEverywhere || rules.any { it.enabled && (it.hostPackage == pkg || it.hostPackage == "*") }

    /**
     * Cloud not allowed: private, on-device only, whatever [engine] is.
     * Allowed and [engine] is OWUI: remote first with the on-device engines as fallback.
     * [engine] is DEVICE: private, on-device only, even when the cloud is allowed. Allow-everywhere and the
     * per-app rules only open the cloud for a run where Open WebUI was chosen (review of #102).
     */
    fun request(
        system: String,
        user: String,
        cloudAllowed: Boolean,
        engine: KeyboardEngine = KeyboardEngine.DEVICE,
        remoteModel: String? = null,
    ): RouteRequest {
        val remote = cloudAllowed && engine == KeyboardEngine.OWUI
        return RouteRequest(
            history = listOf(ChatMsg(Role.SYSTEM, system), ChatMsg(Role.USER, user)),
            mode = if (remote) RouteMode.REMOTE else RouteMode.LOCAL,
            private = !remote,
            toolsEnabled = false,
            choice = if (remote && !remoteModel.isNullOrBlank()) ModelChoice.Remote(remoteModel) else ModelChoice.Auto,
            ephemeral = true,
        )
    }

    /** Words for the Debug panel `ime_run` record. Never text, never an app name. */
    fun logWords(cloudAllowed: Boolean, engine: KeyboardEngine): String =
        "cloud=${if (cloudAllowed) "allowed" else "denied"}; choice=${engine.logWord}"
}
