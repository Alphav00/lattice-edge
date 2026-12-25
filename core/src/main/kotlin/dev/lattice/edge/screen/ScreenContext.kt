package dev.lattice.edge.screen

import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.engine.ContextBudget.systemHeaderMaxChars

/** One block of screen text, or a screen picture, captured for one turn. */
data class ScreenContextBlock(
    val text: String,
    val isPicture: Boolean = false,
)

/** All the blocks captured for one turn, plus how much of each the model may see. */
class ScreenContextBlocks(
    val blocks: List<ScreenContextBlock>,
    val maxCharsLocal: Int,
    val maxCharsCloud: Int,
) {
    /** The words the screen contributed, for the Debug panel and the turn log. */
    fun logWords(): String = blocks.joinToString(" ") { it.text }.split(Regex("\s+")).count { it.isNotEmpty() }.toString() + " words"

    companion object {
        /** Build the blocks from the captured screen text, scaled to the window. */
        fun blocks(text: String, maxCharsLocal: Int, maxCharsCloud: Int): ScreenContextBlocks {
            val trimmed = text.trim()
            val one = if (trimmed.isEmpty()) emptyList() else listOf(ScreenContextBlock(trimmed))
            return ScreenContextBlocks(one, maxCharsLocal, maxCharsCloud)
        }
    }
}

/** How much screen text a turn may carry, scaled to the window. */
object ScreenContext {
    /** Hard cap for the reduced (local) screen budget. */
    const val REDUCED_MAX_CHARS = 4000

    /** The local screen budget for this window. */
    fun localMaxChars(windowTokens: Int): Int =
        ContextBudget.screenLocalMaxChars(windowTokens)

    /** The cloud screen budget for this window. */
    fun cloudMaxChars(windowTokens: Int): Int =
        ContextBudget.screenCloudMaxChars(windowTokens)

    /** Cap a screen block to [max] chars. */
    fun capped(text: String, max: Int): String =
        if (text.length <= max) text else text.take(max)
}
