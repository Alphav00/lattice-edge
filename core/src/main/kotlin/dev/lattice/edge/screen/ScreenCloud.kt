package dev.lattice.edge.screen

import dev.lattice.edge.ime.CloudRule
import dev.lattice.edge.ime.SCREEN_RULE_ACTION

/** The app behind Val's panel, as the screen guard names it. Read without any of its screen text. */
data class ScreenHost(val hostPackage: String, val appLabel: String? = null)

/**
 * Per-app permission for screen text to reach Open WebUI (#123, cloud slice). The permission is a stored
 * cloud rule `<package>|SCREEN`, the same row shape the keyboard writes, so [dev.lattice.edge.ime.ImeRouterPolicy]
 * stays the one gate. Pure, so the JVM tests it.
 */
object ScreenCloud {
    /** The stored rule id, the same `<package>|<action>` form the keyboard uses. */
    fun ruleId(pkg: String): String = "$pkg|$SCREEN_RULE_ACTION"

    /** Packages whose screen text may go to Open WebUI, sorted. A `*` rule never counts (it opens nothing for SCREEN). */
    fun allowedApps(rules: List<CloudRule>): List<String> = rules
        .filter { it.enabled && it.action == SCREEN_RULE_ACTION && it.hostPackage != "*" && it.hostPackage.isNotBlank() }
        .map { it.hostPackage }
        .distinct()
        .sorted()

    fun isAllowed(rules: List<CloudRule>, pkg: String): Boolean = pkg in allowedApps(rules)

    /**
     * Whether Val's panel may offer the cloud switch for [host]. Never while Private mode is on, and never for
     * an app whose screen is not read at all (unknown, this app, never-AI or deny-listed): the same refusals
     * as [ScreenRedactor.redact], so the switch only shows where it could ever matter.
     */
    fun offerable(host: ScreenHost?, neverAi: Set<String>, ownPackage: String, denyList: Set<String>, privateMode: Boolean): Boolean {
        if (privateMode || host == null) return false
        val pkg = host.hostPackage.trim()
        if (pkg.isEmpty() || pkg == ownPackage || pkg in neverAi) return false
        return !ScreenDenyList.matches(denyList, pkg)
    }

    /** The one-time warning shown before the switch turns on for an app. */
    fun warning(appName: String): String =
        "When an answer goes to Open WebUI, $appName's visible text goes with it. Password fields, sensitive views, " +
            "card and ID numbers, codes, email addresses and phone numbers are removed first, and the turn is not saved " +
            "as a chat in Open WebUI. Private mode always keeps it on this phone."
}
