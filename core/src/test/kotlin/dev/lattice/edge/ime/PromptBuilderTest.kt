package dev.lattice.edge.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptBuilderTest {
    @Test fun grid_order_not_tap_order() {
        var a = emptySet<Macro>(); var b = emptySet<Macro>()
        a = PromptBuilder.toggle(PromptBuilder.toggle(a, Macro.AUDIT), Macro.DECONSTRUCT)
        b = PromptBuilder.toggle(PromptBuilder.toggle(b, Macro.DECONSTRUCT), Macro.AUDIT)
        val pa = PromptBuilder.preview(PromptBuilder.Spec(macros = a), "x")
        val pb = PromptBuilder.preview(PromptBuilder.Spec(macros = b), "x")
        assertEquals(pa, pb); assertEquals(sha256(pa), sha256(pb))
        assertTrue(pa.indexOf(Macro.DECONSTRUCT.fragment) < pa.indexOf(Macro.AUDIT.fragment))
    }
    @Test fun table_yaml_exclusive_others_free() {
        val s = PromptBuilder.toggle(PromptBuilder.toggle(emptySet(), Macro.TABLE), Macro.YAML_SPEC)
        assertEquals(setOf(Macro.YAML_SPEC), s)
        val t = PromptBuilder.toggle(PromptBuilder.toggle(emptySet(), Macro.COMPRESS), Macro.SYNTHESIZE)
        assertEquals(setOf(Macro.COMPRESS, Macro.SYNTHESIZE), t)
    }
    @Test fun placeholder_and_append() {
        assertEquals("Fix: hi!", PromptBuilder.user(PromptBuilder.Spec(savedBody = "Fix: {{text}}!"), "hi"))
        assertEquals("Fix\n\nhi", PromptBuilder.user(PromptBuilder.Spec(savedBody = "Fix"), "hi"))
        assertEquals("hi", PromptBuilder.user(PromptBuilder.Spec(), "hi"))
    }
    @Test fun tone_length_deterministic_fixed_order() {
        val s = PromptBuilder.Spec(refine = RefineAction.POLISH, tone = Tone.FORMAL, length = Length.SHORTER)
        val p = PromptBuilder.system(s)
        assertEquals(p, PromptBuilder.system(s.copy()))
        assertTrue(p.indexOf(Tone.FORMAL.fragment!!) < p.indexOf(Length.SHORTER.fragment!!))
        assertFalse(PromptBuilder.system(PromptBuilder.Spec()).contains("tone"))
    }
    @Test fun custom_macros_after_builtins_in_grid_order() {
        val p = PromptBuilder.system(PromptBuilder.Spec(macros = setOf(Macro.AUDIT),
            custom = listOf(CustomMacro("2", "B", "frag-b", 2), CustomMacro("1", "A", "frag-a", 1))))
        assertTrue(p.indexOf(Macro.AUDIT.fragment) < p.indexOf("frag-a"))
        assertTrue(p.indexOf("frag-a") < p.indexOf("frag-b"))
    }
    @Test fun refine_instructions_pin_language_and_length() {
        val tighten = PromptBuilder.system(PromptBuilder.Spec(refine = RefineAction.TIGHTEN))
        val polish = PromptBuilder.system(PromptBuilder.Spec(refine = RefineAction.POLISH))
        for (p in listOf(tighten, polish)) {
            assertTrue(p, "same language as the text" in p)
            assertTrue(p, "no preamble, quotes, commentary, or leading blank lines" in p)
        }
        assertTrue(tighten, "Never make it longer than the original" in tighten)
        assertTrue(polish, "Keep about the same length" in polish)
        assertFalse(polish, "longer than the original" in polish)
    }
    @Test fun refine_instructions_stay_short() {
        for (a in listOf(RefineAction.TIGHTEN, RefineAction.POLISH)) {
            assertTrue(PromptBuilder.system(PromptBuilder.Spec(refine = a)).length < 300)
        }
    }
}
