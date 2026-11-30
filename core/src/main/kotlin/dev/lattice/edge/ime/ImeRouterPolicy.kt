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

/** Wraps the :core Router: tools always off; private unless a cloud rule allows (default deny). */
object ImeRouterPolicy {
    fun cloudAllowed(rules: List<CloudRule>, pkg: String, action: ImeAction, savedAllowsCloud: Boolean = true): Boolean {
        if (!savedAllowsCloud) return false
        return rules.any { it.enabled && it.action == action.key && (it.hostPackage == pkg || it.hostPackage == "*") }
    }

    fun request(system: String, user: String, cloudAllowed: Boolean): RouteRequest = RouteRequest(
        history = listOf(ChatMsg(Role.SYSTEM, system), ChatMsg(Role.USER, user)),
        mode = if (cloudAllowed) RouteMode.AUTO else RouteMode.LOCAL,
        private = !cloudAllowed,
        toolsEnabled = false,
        choice = ModelChoice.Auto,
        ephemeral = true,
    )
}
