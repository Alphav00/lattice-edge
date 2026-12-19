package dev.lattice.edge.screen

/**
 * Marks stored chat rows that came from, or were answered with, on-device screen text (#123). The mark is a
 * part of the row's routeReason, so no schema change is needed. While a marked row is in the history the Router
 * offers no off-device tool ([dev.lattice.edge.model.ChatMsg.localOnly]).
 */
object LocalOnlyRows {
    /** The mark written now. Neutral on purpose: images (#149) are local-only too, not only screen text. */
    const val MARKER = "on-device only"

    /** The mark older builds wrote (#123). Rows that carry it are still local-only. */
    const val LEGACY_MARKER = "screen: on-device only"

    fun isMarked(routeReason: String?): Boolean =
        routeReason?.split("; ")?.any { it == MARKER || it == LEGACY_MARKER } == true

    /** [routeReason] with the mark added once; a row that has the legacy mark keeps it as it is. */
    fun mark(routeReason: String?): String =
        if (isMarked(routeReason)) routeReason.orEmpty()
        else listOfNotNull(routeReason?.takeIf { it.isNotBlank() }, MARKER).joinToString("; ")

    /**
     * Whether the turn's rows must be marked. A screen turn always is, and so is a later turn that saw marked
     * rows in its history, because its reply may build on them.
     */
    fun taints(screenTurn: Boolean, historyHadMarked: Boolean): Boolean = screenTurn || historyHadMarked
}
