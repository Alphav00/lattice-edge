package dev.lattice.edge.avatar

import dev.lattice.edge.gate.GateFailure
import dev.lattice.edge.gate.GateResult
import dev.lattice.edge.gate.MacroBundleValidator
import dev.lattice.edge.gate.ZeroPlaceholderGate
import dev.lattice.edge.ime.Macro
import dev.lattice.edge.ime.PromptBuilder

/**
 * Quick-macro chips in the companion's ask panel (#115). A chip adds one built-in macro's instruction
 * to the ask; the expanded prompt goes through the pre-dispatch gate (G1) before anything is sent.
 */
object OverlayMacros {
    /** Primary quick-macro chips (legacy 4-chip subset preserved for compatibility). */
    val CHIPS: List<Macro> = listOf(Macro.COMPRESS, Macro.EXTRACT, Macro.AUDIT, Macro.SYNTHESIZE)

    /** All 12 built-in macros surfaced in the avatar overlay panel. */
    val ALL_MACROS: List<Macro> = Macro.entries

    /** A gated chip ask: [instruction] goes into the system prompt, [question] is the user message. */
    data class Expanded(val macroId: String, val instruction: String, val question: String) {
        /** The full prompt the gate checked. */
        val prompt: String get() = instruction + "\n\n" + question
    }

    /** Chip label, e.g. "Compress" for COMPRESS, "Think then lock" for THINK_THEN_LOCK. */
    fun label(macro: Macro): String =
        macro.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercaseChar() }

    /** System instruction for one macro: the neutral header plus the macro's fragment. */
    fun instruction(macro: Macro): String = PromptBuilder.system(PromptBuilder.Spec(macros = setOf(macro)))

    /** Validates a plain free-text ask through [ZeroPlaceholderGate.validatePreDispatch]. */
    fun validateFreeText(question: String, targetId: String = "OVERLAY_FREE_TEXT"): GateResult<String> {
        val q = question.trim()
        if (q.isEmpty()) {
            return GateResult.HardStop(
                GateFailure("ZP-04", "ERR_EMPTY_DISPATCH", "Question for $targetId is blank", listOf(targetId))
            )
        }
        return when (val r = ZeroPlaceholderGate.validatePreDispatch(q, targetId)) {
            is GateResult.Pass -> GateResult.Pass(q)
            is GateResult.HardStop -> GateResult.HardStop(r.failure)
        }
    }

    /** Expands a chip by its macro id; an id outside the built-in 12 is a hard stop. */
    fun expand(macroId: String, question: String): GateResult<Expanded> {
        val macro = Macro.entries.firstOrNull { it.name == macroId }
        if (macro == null || macroId !in MacroBundleValidator.BUILTIN_12_MACRO_IDS) {
            return GateResult.HardStop(
                GateFailure("VR-02", "ERR_MACRO_ID", "Unknown macro_id: $macroId", listOf(macroId))
            )
        }
        return expand(macro, question)
    }

    /** Expands [macro] with [question] and runs [ZeroPlaceholderGate.validatePreDispatch] on the result. */
    fun expand(macro: Macro, question: String): GateResult<Expanded> {
        val macroId = macro.name
        if (macroId !in MacroBundleValidator.BUILTIN_12_MACRO_IDS) {
            return GateResult.HardStop(
                GateFailure("VR-02", "ERR_MACRO_ID", "Unknown macro_id: $macroId", listOf(macroId))
            )
        }
        val q = question.trim()
        if (q.isEmpty()) {
            return GateResult.HardStop(
                GateFailure("ZP-04", "ERR_EMPTY_DISPATCH", "Question for $macroId is blank", listOf(macroId))
            )
        }
        val expanded = Expanded(macroId, instruction(macro), q)
        return when (val r = ZeroPlaceholderGate.validatePreDispatch(expanded.prompt, macroId)) {
            is GateResult.Pass -> GateResult.Pass(expanded)
            is GateResult.HardStop -> GateResult.HardStop(r.failure)
        }
    }

    /** One-line panel status for a blocked chip ask. */
    fun blockedStatus(failure: GateFailure): String = "Blocked by gate ${failure.gateId}: ${failure.message}"
}
