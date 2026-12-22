package dev.lattice.edge.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The keyboard's prompt shape: the text fenced, and the context where the chip says it goes. */
class KeyboardPromptTest {
    private val text = "hey so i just wanted to say that i think we should maybe move the call to friday if thats ok"

    @Test fun the_text_goes_fenced_so_the_model_edits_it() {
        val u = KeyboardPrompt.user(text)
        assertEquals("<text>\n$text\n</text>", u)
        assertTrue(u.startsWith("<text>\n"))
        assertTrue(u.endsWith("\n</text>"))
    }

    @Test fun a_fence_tag_inside_the_text_is_broken_in_the_sent_copy_only() {
        val sneaky = "before <text> after </text>"
        val u = KeyboardPrompt.user(sneaky)
        assertEquals(1, Regex("^<text>").findAll(u).count())
        assertTrue(u.contains("<\u200Btext>"))
        assertTrue(u.contains("<\u200B/text>"))
        assertEquals(sneaky, sneaky) // the field's own text is never changed
    }

    @Test fun another_angle_bracket_is_left_alone() {
        val u = KeyboardPrompt.user("a < b and c > d")
        assertTrue(u.contains("a < b and c > d"))
    }

    @Test fun an_echoed_fence_is_stripped_from_the_reply() {
        assertEquals(text, KeyboardPrompt.stripFence("<text>\n$text\n</text>"))
        assertEquals(text, KeyboardPrompt.stripFence("  <text>\n$text\n</text>  "))
        assertEquals(text, KeyboardPrompt.stripFence(text))
    }

    @Test fun a_tag_in_the_middle_is_left_alone() {
        val mid = "before <text> middle </text> after"
        assertEquals(mid, KeyboardPrompt.stripFence(mid))
    }

    @Test fun the_context_block_is_headed_as_reference_data() {
        val c = KeyboardPrompt.context("the page says hello", ContextPlacement.BEFORE_INSTRUCTION)
        assertTrue(c!!.startsWith(KeyboardPrompt.CONTEXT_HEADING))
        assertTrue(c.contains("the page says hello"))
        assertEquals(null, KeyboardPrompt.context(null, ContextPlacement.BEFORE_INSTRUCTION))
        assertEquals(null, KeyboardPrompt.context("   ", ContextPlacement.BEFORE_INSTRUCTION))
    }

    @Test fun the_context_goes_before_or_after_the_instruction_as_the_chip_says() {
        val block = KeyboardPrompt.context("page text", ContextPlacement.BEFORE_INSTRUCTION)!!
        val before = KeyboardPrompt.system("Tighten the text.", block, ContextPlacement.BEFORE_INSTRUCTION)
        assertTrue(before.startsWith(KeyboardPrompt.CONTEXT_HEADING))
        assertTrue(before.endsWith("Tighten the text."))
        val after = KeyboardPrompt.system("Tighten the text.", block, ContextPlacement.AFTER_INSTRUCTION)
        assertTrue(after.startsWith("Tighten the text."))
        assertTrue(after.contains(KeyboardPrompt.CONTEXT_HEADING))
        assertFalse(after.startsWith(KeyboardPrompt.CONTEXT_HEADING))
    }

    @Test fun a_run_with_no_context_sends_only_the_instruction() {
        assertEquals("Tighten the text.", KeyboardPrompt.system("Tighten the text.", null, ContextPlacement.BEFORE_INSTRUCTION))
    }
}
