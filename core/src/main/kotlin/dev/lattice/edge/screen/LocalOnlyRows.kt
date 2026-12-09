package dev.lattice.edge.screen

/**
 * Marks stored chat rows that came from, or were answered with, on-device screen text (#123). The mark is a
 * part of the row's routeReason, so no schema change is needed. The Router drops marked rows from the history
 * it sends to Open WebUI ([dev.lattice.edge.model.ChatMsg.localOnly]).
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
     * Whether the turn's rows must be marked. A screen turn always is. A later turn answered on the phone
     * is too when marked rows were in the history it saw, because its reply may build on them. A turn
     * Open WebUI answered saw none (the Router filtered them), so it stays unmarked.
     */
    fun taints(screenTurn: Boolean, historyHadMarked: Boolean, answeredByCloud: Boolean): Boolean =
        screenTurn || (historyHadMarked && !answeredByCloud)
}
