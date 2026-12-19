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
    /** A `/swarm` task the user typed. Only a rule that names this package and SWARM opens it, like [Screen]. */
    data object Swarm : ImeAction { override val key = SWARM_RULE_ACTION }
    data class Saved(val id: String) : ImeAction { override val key get() = "SAVED:$id" }
}

/**
 * Cloud-rule action that covers every saved Library prompt for one app. Without it a per-app rule could only
 * name one prompt by id ("SAVED:<id>"), and the keyboard offers no such row, so Library prompts never matched.
 * The keyboard writes this one row per app and reads it for every Library prompt, so the switch in the
 * drawer and the policy always look at the same row. The per-prompt form is written by nobody and read
 * by nobody.
 */
const val SAVED_RULE_ACTION = "SAVED"

/** Cloud-rule action for screen text (#123). Neither allow-everywhere nor a `*` rule opens it. */
const val SCREEN_RULE_ACTION = "SCREEN"

/** Cloud-rule action for a typed `/swarm` task. Neither allow-everywhere nor a `*` rule opens it. */
const val SWARM_RULE_ACTION = "SWARM"

/** Actions that only a rule for the very app opens: never the allow-everywhere flag, never a `*` rule. */
private val APP_RULE_ONLY = listOf(SCREEN_RULE_ACTION, SWARM_RULE_ACTION)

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
     * The rule keys the keyboard offers a switch for (spec 4.3). The drawer reads this list and
     * [cloudOpenFor] asks the same question the gate asks, so the switch, the HUD and the gate
     * cannot disagree.
     */
    val KEYBOARD_RULE_ACTIONS: List<String> = listOf(
        ImeAction.Refine(RefineAction.TIGHTEN).key,
        ImeAction.Refine(RefineAction.POLISH).key,
        ImeAction.Refine(RefineAction.DECONSTRUCT).key,
        ImeAction.MacroRun.key,
        ImeAction.ToneLength.key,
        ImeAction.Translate.key,
        SAVED_RULE_ACTION,
    )

    /**
     * Default deny. Cloud is allowed only when a saved prompt (if one is used) allows it AND either
     * [allowEverywhere] (one stored flag, off by default) is on or a rule matches the host package
     * (or `*`) and the action. A rule that names this package and the action decides on its own,
     * before the flag and before a wildcard rule. The saved prompt's own `allowCloud = false` beats
     * the flag. [privateMode] (the app's Private setting) beats everything: no cloud at all.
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
        return appRuleAllowed(rules, pkg, ruleKeysFor(action), allowEverywhere)
    }

    /**
     * The rule keys that open [action]. Library prompts share one row per app ([SAVED_RULE_ACTION]):
     * the keyboard writes no per-prompt row, so the switch and the policy read the same row.
     */
    private fun ruleKeysFor(action: ImeAction): List<String> =
        if (action is ImeAction.Saved) listOf(SAVED_RULE_ACTION) else listOf(action.key)

    /**
     * The per-app, per-action permission the keyboard's switch shows and toggles.
     *
     * A rule that names this package and one of [actionKeys] decides on its own: on opens the cloud
     * for this app, off shuts it even when the allow-everywhere flag or a `*` rule would otherwise
     * open it. Without such a rule the flag opens the action, and a `*` rule opens it everywhere.
     * When several keys are asked at once, the first key that has a rule of its own decides.
     *
     * Screen text and swarm tasks are the exception: only a rule for this very app opens them, never
     * the flag and never a `*` rule (VAL_OVERLAY.md, Screen context).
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
        // Screen text is the most personal thing the app reads: only a rule for this very app opens the
        // cloud, never the flag, never a wildcard and never a row for another action.
        // A swarm task leaves the phone too, so it follows the same rule.
        APP_RULE_ONLY.firstOrNull { it in actionKeys }?.let { key ->
            return rules.firstOrNull { it.hostPackage == pkg && it.action == key }?.enabled == true
        }
        val explicit = rules.filter { it.hostPackage == pkg && it.action in actionKeys }
        val decided = actionKeys.mapNotNull { key -> explicit.firstOrNull { it.action == key } }.firstOrNull()
        if (decided != null) return decided.enabled
        if (allowEverywhere) return true
        return rules.any { it.enabled && it.hostPackage == "*" && it.action in actionKeys }
    }

    /**
     * True when some cloud permission is open for [pkg]: at least one keyboard action would be
     * allowed, asked exactly as [cloudAllowed] asks, so the HUD chip and the model-list load agree
     * with the gate. Always false when [privateMode] is on.
     */
    fun cloudOpenFor(rules: List<CloudRule>, pkg: String, allowEverywhere: Boolean, privateMode: Boolean = false): Boolean {
        if (privateMode) return false
        return KEYBOARD_RULE_ACTIONS.any { appRuleAllowed(rules, pkg, listOf(it), allowEverywhere) }
    }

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
