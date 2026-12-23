package dev.lattice.edge.ime

import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.engine.GenerationOptions
import kotlin.math.ceil

/**
 * Output token cap for keyboard rewrite actions (#95).
 *
 * Prompt wording alone cannot stop a runaway rewrite from running to the 5-minute limit.
 * For in-place rewrites ([PromptBuilder.isRewrite]), caps the reply at roughly [MULTIPLIER]x
 * the source text's estimated token count with a [FLOOR] so short messages are never cut off.
 * Non-rewrite actions (analysis macros, translations, saved prompts) return null (uncapped).
 */
object RewriteCap {
    const val MULTIPLIER = 1.5
    const val FLOOR = 128

    /** Token cap for a rewrite of [sourceText], clamped to [GenerationOptions.RANGES.maxTokens]. */
    fun maxTokens(sourceText: String, multiplier: Double = MULTIPLIER, floor: Int = FLOOR): Int {
        val est = ContextBudget.estimate(sourceText)
        val scaled = ceil(est * multiplier).toInt()
        return scaled.coerceAtLeast(floor).coerceIn(GenerationOptions.RANGES.maxTokens)
    }

    /** Returns a rewrite output cap when [spec] is an in-place rewrite, or null otherwise. */
    fun forRun(
        spec: PromptBuilder.Spec,
        sourceText: String,
        multiplier: Double = MULTIPLIER,
        floor: Int = FLOOR,
    ): Int? = if (PromptBuilder.isRewrite(spec)) maxTokens(sourceText, multiplier, floor) else null
}
