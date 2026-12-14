package dev.lattice.edge.defense

/**
 * Checks what a system agent sends to the strike-back AppFunctions, before any action runs.
 *
 * The opt-in is the user's own switch in Settings > Consent. It is off by default, and a call
 * that finds it off throws instead of doing anything.
 */
object AgentRequest {
    /** Android package names are short. A longer string is not a package name. */
    const val MAX_PACKAGE_NAME = 255

    /** The trimmed package name, or null when [raw] cannot be one. */
    fun packageName(raw: String): String? {
        val name = raw.trim()
        if (name.isEmpty() || name.length > MAX_PACKAGE_NAME) return null
        val parts = name.split('.')
        if (parts.size < 2) return null
        val valid = parts.all { part ->
            part.isNotEmpty() && part.first().isLetter() &&
                part.all { it.isLetterOrDigit() || it == '_' }
        }
        return name.takeIf { valid }
    }
}
