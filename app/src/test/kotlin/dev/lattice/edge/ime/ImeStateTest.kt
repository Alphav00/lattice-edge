package dev.lattice.edge.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The Apply guard reads ImeState: only a candidate that finished with Done can be written into the field (spec 3.4). */
class ImeStateTest {
    @Test fun unfinished_candidate_shows_but_cannot_be_applied() {
        val s = ImeState()
        s.candidates.add(Candidate("Half a sen", done = false)); s.index = 0
        assertEquals("Half a sen", s.visible)
        assertNull(s.applyable)
    }

    @Test fun finished_candidate_can_be_applied() {
        val s = ImeState()
        s.candidates.add(Candidate("Half a sen", done = false))
        s.candidates.add(Candidate("Whole sentence.", done = true)); s.index = 1
        assertEquals("Whole sentence.", s.applyable)
    }

    @Test fun empty_failed_run_shows_no_diff() {
        val s = ImeState()
        s.candidates.add(Candidate("", done = false)); s.index = 0
        s.streaming = true
        assertEquals("", s.deckText)
        s.streaming = false
        assertNull(s.deckText)
        assertNull(s.applyable)
    }

    @Test fun custom_macro_ids_toggle_and_clear_independently_of_built_in_macros() {
        val s = ImeState()
        assertEquals(emptySet<String>(), s.customMacroIds)

        s.customMacroIds = s.customMacroIds + "macro-1"
        s.macros = PromptBuilder.toggle(s.macros, Macro.AUDIT)
        assertEquals(setOf("macro-1"), s.customMacroIds)
        assertEquals(setOf(Macro.AUDIT), s.macros)

        s.customMacroIds = s.customMacroIds - "macro-1"
        assertEquals(emptySet<String>(), s.customMacroIds)
        assertEquals(setOf(Macro.AUDIT), s.macros)

        s.customMacroIds = setOf("macro-1", "macro-2")
        s.customMacroIds = emptySet()
        s.macros = emptySet()
        assertEquals(emptySet<String>(), s.customMacroIds)
        assertEquals(emptySet<Macro>(), s.macros)
    }
}
