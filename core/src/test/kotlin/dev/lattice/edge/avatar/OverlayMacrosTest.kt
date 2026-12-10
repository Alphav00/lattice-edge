package dev.lattice.edge.avatar

import dev.lattice.edge.gate.GateResult
import dev.lattice.edge.gate.MacroBundleValidator
import dev.lattice.edge.ime.Macro
import dev.lattice.edge.ime.PromptBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayMacrosTest {
    private fun stopGate(res: GateResult<OverlayMacros.Expanded>): String {
        assertTrue("Expected HardStop, got $res", res is GateResult.HardStop)
        return (res as GateResult.HardStop).failure.gateId
    }

    @Test fun chip_ask_passes_with_instruction_and_question() {
        val res = OverlayMacros.expand(Macro.COMPRESS, "  The meeting moved from Tuesday to Thursday at 3 pm.  ")
        assertTrue("Expected Pass, got $res", res is GateResult.Pass<*>)
        val e = (res as GateResult.Pass<OverlayMacros.Expanded>).value
        assertEquals("COMPRESS", e.macroId)
        assertEquals("The meeting moved from Tuesday to Thursday at 3 pm.", e.question)
        assertEquals(PromptBuilder.HEADER + "\n" + Macro.COMPRESS.fragment, e.instruction)
        assertTrue(e.prompt.startsWith(e.instruction) && e.prompt.endsWith(e.question))
    }

    @Test fun every_built_in_macro_expands_cleanly() {
        for (m in Macro.entries) {
            val res = OverlayMacros.expand(m, "Summarise the release notes for version 2.")
            assertTrue("Expected Pass for $m, got $res", res is GateResult.Pass<*>)
        }
    }

    @Test fun chips_are_built_in_macros() {
        assertEquals(4, OverlayMacros.CHIPS.size)
        for (m in OverlayMacros.CHIPS) assertTrue(m.name in MacroBundleValidator.BUILTIN_12_MACRO_IDS)
        assertEquals(MacroBundleValidator.BUILTIN_12_MACRO_IDS, Macro.entries.map { it.name })
    }

    @Test fun placeholder_in_a_chip_ask_is_a_hard_stop() {
        assertEquals("ZP-01", stopGate(OverlayMacros.expand(Macro.EXTRACT, "TODO: list the owners")))
        assertEquals("ZP-02", stopGate(OverlayMacros.expand(Macro.AUDIT, "The plan is to ship and then...")))
        assertEquals("ZP-03", stopGate(OverlayMacros.expand(Macro.SYNTHESIZE, "Merge {{notes}} into one")))
        assertEquals("ZP-05", stopGate(OverlayMacros.expand(Macro.COMPRESS, "lorem ipsum dolor sit amet")))
        assertEquals("ZP-06", stopGate(OverlayMacros.expand(Macro.COMPRESS, "Budget is [TBD] this year")))
    }

    @Test fun blank_question_is_zp04() {
        for (q in listOf("", "   ", "\n\t")) assertEquals("ZP-04", stopGate(OverlayMacros.expand(Macro.AUDIT, q)))
    }

    @Test fun unknown_macro_id_is_a_hard_stop() {
        val res = OverlayMacros.expand("NOT_A_MACRO", "Explain this error")
        assertEquals("VR-02", stopGate(res))
        assertEquals("ERR_MACRO_ID", (res as GateResult.HardStop).failure.code)
        assertTrue(OverlayMacros.expand("AUDIT", "Explain this error") is GateResult.Pass<*>)
    }

    @Test fun blocked_status_names_the_gate() {
        val res = OverlayMacros.expand(Macro.EXTRACT, "TODO: list the owners") as GateResult.HardStop
        val status = OverlayMacros.blockedStatus(res.failure)
        assertTrue(status, status.startsWith("Blocked by gate ZP-01: "))
    }

    @Test fun labels_are_readable() {
        assertEquals("Compress", OverlayMacros.label(Macro.COMPRESS))
        assertEquals("Think then lock", OverlayMacros.label(Macro.THINK_THEN_LOCK))
    }

    @Test fun all_12_macros_are_surfaced_and_free_text_is_gated() {
        assertEquals(12, OverlayMacros.ALL_MACROS.size)
        assertEquals(MacroBundleValidator.BUILTIN_12_MACRO_IDS, OverlayMacros.ALL_MACROS.map { it.name })
        assertTrue(OverlayMacros.validateFreeText("Summarize the architecture") is GateResult.Pass<*>)
        val blocked = OverlayMacros.validateFreeText("Ship [TBD] soon")
        assertTrue(blocked is GateResult.HardStop)
        assertEquals("ZP-06", (blocked as GateResult.HardStop).failure.gateId)
        val blank = OverlayMacros.validateFreeText("   ")
        assertTrue(blank is GateResult.HardStop)
        assertEquals("ZP-04", (blank as GateResult.HardStop).failure.gateId)
    }
}
