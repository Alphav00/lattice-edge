package dev.lattice.edge.download

/**
 * The debug-only adb import (#267): which file to import and on which Models card. Pure, so the refusal
 * rules are JVM-tested. Only a plain file name is accepted: no folder, no path separator, no "..", no
 * hidden file, so the command can only reach the app's own import folder.
 */
object DebugImportRequest {
    enum class Card { CHAT, DECISION, GGUF }

    sealed interface Parsed {
        data class Ok(val name: String, val card: Card) : Parsed
        data class Bad(val message: String) : Parsed
    }

    fun parse(name: String?, card: String?): Parsed {
        val n = name?.trim().orEmpty()
        if (n.isEmpty()) return Parsed.Bad("no file name (--es name <file>)")
        if ('/' in n || '\\' in n || n.contains("..") || n.startsWith(".") || n.any { it.code < 32 }) {
            return Parsed.Bad("only a plain file name in the import folder is allowed")
        }
        val c = when (card?.trim()?.lowercase()) {
            null, "", "chat" -> Card.CHAT
            "decision" -> Card.DECISION
            "gguf" -> Card.GGUF
            else -> return Parsed.Bad("unknown card '$card' (chat, decision or gguf)")
        }
        return Parsed.Ok(n, c)
    }

    /** Folder under the app's external files dir that adb pushes into (no storage permission needed). */
    const val FOLDER = "import"
}
