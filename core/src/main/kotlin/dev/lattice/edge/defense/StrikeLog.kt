package dev.lattice.edge.defense

/**
 * Reads the threat word out of a Debug panel `defense` line.
 *
 * The status row shows only this word's [Threat.label]. It never shows the attack's text, a host
 * package or a message: those are not in the line to begin with, and this check makes sure only a
 * known threat word can reach the row.
 */
object StrikeLog {
    private const val APP_PREFIX = "appfn:"

    /** The threat word in [detail], or null when the line is a step and not a strike. */
    fun word(detail: String): String? {
        val bare = detail.removePrefix(APP_PREFIX)
        return Threat.entries.firstOrNull { it.word == bare }?.word
    }
}
