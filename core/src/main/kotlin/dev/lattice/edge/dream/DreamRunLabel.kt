package dev.lattice.edge.dream

/** The "Last run" line of the Learning settings: the outcome, and why when a run was refused or ended early. */
object DreamRunLabel {
    fun describe(outcome: String, errorText: String?, ended: Boolean): String {
        if (!ended) return "running"
        val base = outcome.lowercase().replace('_', ' ')
        val why = errorText?.takeIf { it.isNotBlank() }?.let(::reason) ?: return base
        return "$base: $why"
    }

    fun reason(code: String): String = when (code) {
        DreamRefusal.RECENT_CHAT.name -> "waiting for 10 quiet minutes after a chat"
        DreamRefusal.CHAT_STREAMING.name -> "a chat was running"
        DreamRefusal.ALREADY_RUNNING.name -> "another dream was running"
        DreamRefusal.ENGINE_NOT_GEMMA.name -> "the on-device engine is not LiteRT-LM"
        DreamRefusal.GEMMA_NOT_INSTALLED.name -> "no LiteRT-LM model is installed"
        DreamRefusal.OPEN_WEBUI_NOT_ALLOWED.name -> "Open WebUI is not allowed"
        DreamRefusal.OPEN_WEBUI_UNHEALTHY.name -> "Open WebUI did not answer"
        DreamRefusal.METERED_NETWORK.name -> "the network is metered"
        else -> code.lowercase().replace('_', ' ')
    }
}
