package dev.lattice.edge.router

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role

/**
 * Chi 2026-12-19: one screen read or picture must not switch web access off for the whole chat. The off-device
 * gate now judges only the current turn ([currentTurn]); what earlier phone-only rows said (screen text, a
 * picture and the replies made from it) is checked per call instead: every word of theirs worth guarding becomes
 * a masked value, and [OffDeviceToolGate.carriesLocalOnly] refuses any call whose arguments hold one.
 *
 * Guarded words: runs of letters, digits and `-`/`_`/`.`/`@` of at least [MIN_WORD] characters, any digit run of at
 * least [MIN_DIGITS], minus [COMMON]. Errs on the safe side: a clean call that happens to reuse such a word is
 * refused too, and the model is told to ask without it.
 */
object PhoneOnlyWords {
    const val MIN_WORD = 5
    const val MIN_DIGITS = 3

    private val WORD = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}_.@-]*[\\p{L}\\p{N}]|[\\p{L}\\p{N}]")
    private val DIGITS = Regex("\\p{N}{$MIN_DIGITS,}")

    /** Everyday words that carry nothing on their own. Lower case. */
    val COMMON: Set<String> = setOf(
        "about", "after", "again", "before", "being", "could", "every", "first", "hello", "other", "please",
        "should", "thank", "thanks", "their", "there", "these", "thing", "those", "where", "which", "while",
        "would", "your", "yours", "today", "right", "still", "always", "never", "maybe", "really",
    )

    /** The rows of the turn being answered: everything after the last assistant reply. */
    fun currentTurn(history: List<ChatMsg>): List<ChatMsg> =
        history.takeLastWhile { it.role != Role.ASSISTANT }

    /** Rows before the current turn whose text may not leave the phone. */
    fun earlierPhoneOnlyRows(history: List<ChatMsg>): List<ChatMsg> =
        history.dropLast(currentTurn(history).size).filter { it.isPhoneOnly() }

    /** The guarded words of [rows]. */
    fun from(rows: List<ChatMsg>): Set<String> {
        val out = LinkedHashSet<String>()
        for (row in rows) {
            for (m in WORD.findAll(row.content)) {
                val w = m.value.lowercase()
                if (w.length >= MIN_WORD && w !in COMMON) out += w
            }
            DIGITS.findAll(row.content).forEach { out += it.value }
        }
        return out
    }

    fun ChatMsg.isPhoneOnly(): Boolean = localOnly || imageDerived || attachments.isNotEmpty()
}
