package dev.lattice.edge.download

/** The Settings card an import belongs to, so its progress and errors show on that card only (#266 item 3). */
enum class ImportCard { LITERTLM, GGUF, DECISION, VOICE }

/**
 * One import status line and the card that owns it. [busy] while a copy runs (the card shows a progress
 * pill), [failed] for an error (shown in the error colour).
 */
data class ImportStatus(val card: ImportCard, val text: String, val busy: Boolean = false, val failed: Boolean = false) {
    companion object {
        /**
         * The card for a bare status line without an owner (older callers and screenshot fixtures): the old
         * substring rule, kept in one place.
         */
        fun legacyCard(text: String): ImportCard = when {
            "GGUF" in text -> ImportCard.GGUF
            "decision model" in text -> ImportCard.DECISION
            else -> ImportCard.LITERTLM
        }
    }
}
