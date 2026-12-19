package dev.lattice.edge.router

import dev.lattice.edge.model.EngineId

/**
 * What one turn offered the model as tools, and why anything was held back (Chi 2026-12-18: "Why can't they
 * find their tool schema?"). The Router reports one per engine attempt; the app writes [line] to
 * Status > Debug. Names only, never arguments or turn text.
 */
data class ToolOffer(
    val engine: EngineId,
    val offered: List<String>,
    /** Off-device tools (fetch_url, web_search, MCP) left out of this turn, by name. */
    val heldBack: List<String>,
    /** Why [offered] is empty or [heldBack] is not; null when every tool went out. */
    val reason: String?,
) {
    fun line(): String = if (reason == PRIVATE) {
        // Names the on-phone tools a Private turn still offers, so the log never hides one (Chi 2026-12-19, T01).
        "$PRIVATE | ${engine.name.lowercase()}: " + (if (offered.isEmpty()) "no tools" else offered.joinToString(",")) +
            " | $PRIVATE_HELD"
    } else buildString {
        append(engine.name.lowercase()).append(": ")
        append(if (offered.isEmpty()) "no tools" else offered.joinToString(","))
        if (heldBack.isNotEmpty()) append(" | held back ").append(heldBack.joinToString(","))
        reason?.let { append(" | ").append(it) }
    }

    companion object {
        /** First word of a Private-mode turn's line. MCP and web tool names are never listed there. */
        const val PRIVATE = "private"
        const val PRIVATE_HELD = "open_url and web tools held back in Private mode"

        fun privateTurn(engine: EngineId, offered: List<String>) = ToolOffer(engine, offered, emptyList(), PRIVATE)

        /** Why off-device tools may not join [req]; null when they may. Mirrors [offDeviceToolsAllowed]. */
        fun offDeviceBlock(req: RouteRequest): String? = when {
            req.private -> "Private mode is on"
            req.screen != null -> "this turn carries screen text"
            PhoneOnlyWords.currentTurn(req.history).any { it.attachments.isNotEmpty() || it.imageDerived } -> "this message has a picture (pictures never leave the phone)"
            PhoneOnlyWords.currentTurn(req.history).any { it.localOnly } -> "this message is phone-only"
            else -> null
        }

        fun of(
            engine: EngineId,
            req: RouteRequest,
            local: List<String>,
            offDevice: List<String>,
            gemmaTools: Boolean,
        ): ToolOffer {
            val block = offDeviceBlock(req)
            val candidates = local + if (block == null) offDevice else emptyList()
            val held = if (block == null) emptyList() else offDevice
            val engineBlock = when {
                engine == EngineId.NANO || engine == EngineId.GGUF -> "${engine.name.lowercase()} has no tool calling"
                engine == EngineId.GEMMA && !gemmaTools -> "this model file has no tool calling (Gemma .litertlm files only)"
                !req.toolsEnabled -> "tools are off for this turn (On-device tools switch, assist panel or keyboard)"
                candidates.isEmpty() -> "no tools available"
                else -> null
            }
            val offered = if (engineBlock == null) candidates else emptyList()
            val why = listOfNotNull(engineBlock, block?.let { "off-device tools held back: $it" })
            return ToolOffer(engine, offered, held, why.joinToString("; ").ifEmpty { null })
        }
    }
}
