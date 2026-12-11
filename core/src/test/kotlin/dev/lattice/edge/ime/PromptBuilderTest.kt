package dev.lattice.edge.ime

import dev.lattice.edge.hash.sha256
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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
        val p = PromptBuilder.system(
            PromptBuilder.Spec(
                macros = setOf(Macro.AUDIT),
                custom = listOf(CustomMacro("2", "B", "frag-b", 2), CustomMacro("1", "A", "frag-a", 1)),
            ),
        )
        assertTrue(p.indexOf(Macro.AUDIT.fragment) < p.indexOf("frag-a"))
        assertTrue(p.indexOf("frag-a") < p.indexOf("frag-b"))
    }

    private fun sys(spec: PromptBuilder.Spec) = PromptBuilder.system(spec)
    private val tighten = PromptBuilder.Spec(refine = RefineAction.TIGHTEN)
    private val polish = PromptBuilder.Spec(refine = RefineAction.POLISH)

    @Test fun refine_alone_has_language_length_and_rewrite_rules() {
        val t = sys(tighten); val p = sys(polish)
        for (x in listOf(t, p)) {
            assertTrue(x, PromptBuilder.SAME_LANGUAGE in x)
            assertTrue(x, PromptBuilder.REWRITE_ONLY in x)
        }
        assertTrue(t, PromptBuilder.TIGHTEN_LENGTH in t)
        assertTrue(p, PromptBuilder.POLISH_LENGTH in p)
        assertFalse(p, PromptBuilder.TIGHTEN_LENGTH in p)
        assertTrue(PromptBuilder.REWRITE_ONLY, "Do not wrap it in quotes" in PromptBuilder.REWRITE_ONLY)
    }

    @Test fun refine_with_translate_drops_same_language_rule() {
        val x = sys(polish.copy(translateTo = "French"))
        assertFalse(x, PromptBuilder.SAME_LANGUAGE in x)
        assertTrue(x, "Translate the text into French." in x)
    }

    @Test fun refine_with_explicit_length_drops_keep_length_rule() {
        val x = sys(polish.copy(length = Length.SHORTER))
        assertFalse(x, PromptBuilder.POLISH_LENGTH in x)
        assertTrue(x, "Make it shorter." in x)
        assertTrue(x, PromptBuilder.SAME_LANGUAGE in x)
    }

    @Test fun analysis_macro_alone_has_no_strict_rewrite_wording() {
        val x = sys(PromptBuilder.Spec(macros = setOf(Macro.AUDIT)))
        assertEquals(PromptBuilder.HEADER + "\n" + Macro.AUDIT.fragment, x)
        assertFalse(x, "commentary" in x)
        assertFalse(x, "rewritten" in x)
    }

    @Test fun saved_body_gets_the_neutral_header_only() {
        assertEquals(PromptBuilder.HEADER, sys(PromptBuilder.Spec(savedBody = "Do X: {{text}}")))
        assertFalse(PromptBuilder.HEADER, "commentary" in PromptBuilder.HEADER)
    }

    @Test fun refine_prompt_stays_five_lines_or_fewer() {
        assertTrue(sys(tighten).lines().size <= 5)
        assertTrue(sys(polish).lines().size <= 5)
    }

    @Test fun structured_json_includes_schema_instruction_and_round_trips() {
        for (tone in Tone.entries) {
            val spec = PromptBuilder.Spec(tone = tone, structuredJson = true)
            val systemPrompt = PromptBuilder.system(spec)
            assertTrue(systemPrompt.contains(PromptBuilder.STRUCTURED_JSON_INSTRUCTION))
            assertFalse(systemPrompt.contains(PromptBuilder.REWRITE_ONLY))
            assertFalse(PromptBuilder.replacesText(spec))

            val payload = ToneAdjustmentPayload(
                tone = tone.name,
                targetRegister = TargetRegister.fromTone(tone),
                rewrittenText = "Adjusted text for ${tone.name}",
                constraints = listOf("scope:sentence"),
            )
            val encoded = ToneAdjustmentSchema.encode(payload)
            val decoded = ToneAdjustmentSchema.decode(encoded)
            assertEquals(payload, decoded)
            assertEquals(TONE_ADJUSTMENT_SCHEMA_VERSION, decoded.schemaVersion)
        }

        assertThrows(IllegalArgumentException::class.java) {
            ToneAdjustmentSchema.decode("```json\n{\"tone\":\"FORMAL\",\"target_register\":\"formal\",\"rewritten_text\":\"Hi\",\"schema_version\":\"chi91.tone_adjustment.v1\",\"constraints\":[]}\n```")
        }
    }
}
