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
    /** Screen text read by Val (#123). Only a rule that names this package and SCREEN opens the cloud for it. */
    data object Screen : ImeAction { override val key = SCREEN_RULE_ACTION }
    data class Saved(val id: String) : ImeAction { override val key get() = "SAVED:$id" }
}

/**
 * Cloud-rule action that covers every saved Library prompt for one app. Without it a per-app rule could only
 * name one prompt by id ("SAVED:<id>"), and the keyboard offers no such row, so Library prompts never matched.
 */
const val SAVED_RULE_ACTION = "SAVED"

/** Cloud-rule action for screen text (#123). Neither allow-everywhere nor a `*` rule opens it. */
const val SCREEN_RULE_ACTION = "SCREEN"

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
     * [privateMode] (the app's Private setting) beats everything: no cloud at all.
     */
    fun cloudAllowed(
        rules: List<CloudRule>,
        pkg: String,
        action: ImeAction,
        savedAllowsCloud: Boolean = true,
        allowEverywhere: Boolean = false,
        privateMode: Boolean = false,
    ): Boolean {
        if (privateMode) return false
        if (!savedAllowsCloud) return false
        // Screen text is the most personal thing the app reads: only a rule for this very app opens the cloud.
        if (action is ImeAction.Screen) return rules.any { it.enabled && it.hostPackage == pkg && it.action == SCREEN_RULE_ACTION }
        return appRuleAllowed(rules, pkg, ruleKeysFor(action), allowEverywhere)
    }

    /** The rule keys that open [action]: its own, and for a saved prompt the SAVED wildcard as well. */
    fun ruleKeysFor(action: ImeAction): List<String> =
        if (action is ImeAction.Saved) listOf(action.key, SAVED_RULE_ACTION) else listOf(action.key)

    /**
     * The per-app, per-action permission the keyboard's switch shows and toggles.
     *
     * A rule that names this package and one of [actionKeys] decides on its own: on opens the cloud
     * for this app, off shuts it even when the allow-everywhere flag or a `*` rule would otherwise
     * open it. Without such a rule the flag opens the action, and a `*` rule opens it everywhere.
     *
     * The switch in the keyboard drawer reads this same function, so the display and the policy
     * cannot drift apart.
     */
    fun appRuleAllowed(
        rules: List<CloudRule>,
        pkg: String,
        actionKeys: List<String>,
        allowEverywhere: Boolean = false,
    ): Boolean {
        val explicit = rules.filter { it.hostPackage == pkg && it.action in actionKeys }
        // The most specific key wins: a rule for this exact prompt over the SAVED wildcard.
        val decided = actionKeys.mapNotNull { key -> explicit.firstOrNull { it.action == key } }.firstOrNull()
        if (decided != null) return decided.enabled
        if (allowEverywhere) return true
        return rules.any { it.enabled && it.hostPackage == "*" && it.action in actionKeys }
    }

    /** True when some cloud permission is open for [pkg]: the flag, or any enabled rule for it (or `*`). Used to decide whether to contact the server for a model list. SCREEN rules (Val's screen text) do not count. Always false when [privateMode] is on. */
    fun cloudOpenFor(rules: List<CloudRule>, pkg: String, allowEverywhere: Boolean, privateMode: Boolean = false): Boolean =
        // A SCREEN rule (Val's screen text, #123) opens nothing for the keyboard, so it does not count here.
        !privateMode && (allowEverywhere || rules.any { it.enabled && it.action != SCREEN_RULE_ACTION && (it.hostPackage == pkg || it.hostPackage == "*") })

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
        maxTokens: Int? = null,
    ): RouteRequest {
        val remote = cloudAllowed && engine == KeyboardEngine.OWUI
        return RouteRequest(
            history = listOf(ChatMsg(Role.SYSTEM, system), ChatMsg(Role.USER, user)),
            mode = if (remote) RouteMode.REMOTE else RouteMode.LOCAL,
            private = !remote,
            toolsEnabled = false,
            choice = if (remote && !remoteModel.isNullOrBlank()) ModelChoice.Remote(remoteModel) else ModelChoice.Auto,
            ephemeral = true,
            maxTokens = maxTokens,
        )
    }

    /** Words for the Debug panel `ime_run` record. Never text, never an app name. */
    fun logWords(
        cloudAllowed: Boolean,
        engine: KeyboardEngine,
        privateMode: Boolean = false,
        maxTokens: Int? = null,
    ): String =
        "cloud=${if (cloudAllowed) "allowed" else "denied"}; choice=${engine.logWord}" +
            (if (privateMode) "; private=on" else "") +
            (maxTokens?.let { "; maxTokens=$it" } ?: "")
}
