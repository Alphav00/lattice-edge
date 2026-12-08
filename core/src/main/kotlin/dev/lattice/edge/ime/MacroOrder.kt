package dev.lattice.edge.ime

/**
 * Where each active macro lands in the composed system prompt. Mirrors [PromptBuilder.system]:
 * active built-ins are emitted in [Macro.entries] order, never in tap order.
 */
object MacroOrder {
    /** 1-based composition position of every active macro, in composition order. */
    fun positions(active: Set<Macro>): Map<Macro, Int> {
        val result = LinkedHashMap<Macro, Int>()
        Macro.entries.filter { it in active }.forEachIndexed { i, m -> result[m] = i + 1 }
        return result
    }

    /** 1-based position of [m], or null when it is not active. */
    fun positionOf(active: Set<Macro>, m: Macro): Int? = positions(active)[m]

    /**
     * Spoken description of a macro tile. The order is only spoken when more than one macro is
     * active, because a lone macro has no order to speak of.
     */
    fun describe(code: String, label: String, selected: Boolean, position: Int?, total: Int): String {
        val state = if (selected) "selected" else "not selected"
        val order = if (selected && position != null && total > 1) ", position $position of $total" else ""
        return "$label, $code, $state$order"
    }
}
