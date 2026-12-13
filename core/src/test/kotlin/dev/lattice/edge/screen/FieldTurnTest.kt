package dev.lattice.edge.screen

import dev.lattice.edge.ime.CloudRule
import dev.lattice.edge.ime.SCREEN_RULE_ACTION
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The keyboard's field context block: the same refusals and the same cloud rule as screen text. */
class FieldTurnTest {
    private val host = "com.google.android.gm"

    private fun snapshot(
        fieldText: String = "Hi Sam,\nI will send the files tomorrow.",
        selected: String? = "the files",
        inputType: Int = 1, // TYPE_CLASS_TEXT
        pkg: String? = host,
    ) = FieldSnapshot(
        hostPackage = pkg,
        inputType = inputType,
        fieldText = fieldText,
        selectedText = selected,
    )

    private fun prepare(
        snap: FieldSnapshot = snapshot(),
        neverAi: Set<String> = emptySet(),
        deny: Set<String> = ScreenDenyList.DEFAULT,
        rules: List<CloudRule> = emptyList(),
        privateMode: Boolean = false,
    ): ScreenPrep = FieldTurn.prepare(snap, neverAi, "dev.lattice.edge", deny, rules, privateMode)

    private fun ready(prep: ScreenPrep): ScreenContextBlocks {
        assertTrue("expected Ready, got $prep", prep is ScreenPrep.Ready)
        return (prep as ScreenPrep.Ready).blocks
    }

    @Test fun the_field_and_the_selection_are_rendered_for_the_device() {
        val blocks = ready(prepare())
        val text = blocks.local.text
        assertTrue(text, text.startsWith("In the field now,"))
        assertTrue(text, "Selected: the files" in text)
        assertTrue(text, "Field: Hi Sam, I will send the files tomorrow." in text)
        assertEquals(2, blocks.local.nodes)
        assertEquals(ScreenSource.IME, blocks.source)
        assertTrue(blocks.logWords(), "source=ime" in blocks.logWords())
    }

    @Test fun the_cloud_sees_the_field_only_when_a_rule_for_this_app_and_screen_allows_it() {
        assertTrue(ready(prepare()).cloud.isEmpty)

        val star = listOf(CloudRule("*", SCREEN_RULE_ACTION, true))
        assertTrue(ready(prepare(rules = star)).cloud.isEmpty)

        val other = listOf(CloudRule("com.example.other", SCREEN_RULE_ACTION, true))
        assertTrue(ready(prepare(rules = other)).cloud.isEmpty)

        // A rule for this app but another action opens nothing.
        val otherAction = listOf(CloudRule(host, "MACRO", true))
        assertTrue(ready(prepare(rules = otherAction)).cloud.isEmpty)

        val own = listOf(CloudRule(host, SCREEN_RULE_ACTION, true))
        val allowed = ready(prepare(rules = own))
        assertTrue(allowed.cloudAllowed)
        assertTrue(allowed.cloud.text, "the files" in allowed.cloud.text)

        assertTrue(ready(prepare(rules = own, privateMode = true)).cloud.isEmpty)
    }

    @Test fun this_app_the_never_ai_list_and_the_deny_list_refuse_the_block() {
        assertEquals(ScreenPrep.Refused(ScreenRefusal.OWN_APP), prepare(snapshot(pkg = "dev.lattice.edge")))
        assertEquals(ScreenPrep.Refused(ScreenRefusal.NEVER_AI), prepare(neverAi = setOf(host)))
        assertEquals(ScreenPrep.Refused(ScreenRefusal.DENY_LIST), prepare(snapshot(pkg = "com.chase.sig.android")))
        assertEquals(ScreenPrep.Refused(ScreenRefusal.NO_HOST), prepare(snapshot(pkg = null)))
        assertEquals(ScreenPrep.Refused(ScreenRefusal.NO_HOST), prepare(snapshot(pkg = "")))
    }

    @Test fun a_field_that_is_only_the_selected_text_is_shown_once() {
        val blocks = ready(prepare(snapshot(fieldText = "the files", selected = "the files")))
        assertEquals(1, blocks.local.nodes)
        assertFalse(blocks.local.text, "Field:" in blocks.local.text)
    }

    @Test fun a_long_selection_does_not_push_the_field_line_out() {
        val blocks = ready(prepare(snapshot(fieldText = "the whole draft", selected = "s".repeat(5_000))))
        assertEquals(2, blocks.local.nodes)
        assertTrue(blocks.local.text, "Field: the whole draft" in blocks.local.text)
        assertTrue(blocks.nano.text, blocks.nano.text.length <= FieldTurn.NANO_MAX_CHARS)
        assertTrue(blocks.nano.text, "Field:" in blocks.nano.text)
    }

    @Test fun a_password_field_or_an_unknown_editor_is_refused() {
        // TYPE_CLASS_TEXT | TYPE_TEXT_VARIATION_PASSWORD
        assertEquals(ScreenPrep.Refused(ScreenRefusal.SENSITIVE_FIELD), prepare(snapshot(inputType = 0x81)))
        assertEquals(ScreenPrep.Refused(ScreenRefusal.SENSITIVE_FIELD), prepare(snapshot(inputType = 0)))
        // IME_FLAG_NO_PERSONALIZED_LEARNING
        val noLearning = snapshot().copy(imeOptions = 0x01000000)
        assertEquals(ScreenPrep.Refused(ScreenRefusal.SENSITIVE_FIELD), prepare(noLearning))
    }

    @Test fun numbers_are_masked_as_on_screen() {
        val text = ready(prepare(snapshot(fieldText = "card 4111 1111 1111 1111 please", selected = null))).local.text
        assertTrue(text, "[number]" in text)
        assertFalse(text, "4111" in text)
    }

    @Test fun a_long_field_is_cut_to_the_device_cap() {
        val text = ready(prepare(snapshot(fieldText = "a".repeat(10_000), selected = null))).local.text
        assertTrue(text, text.length <= FieldTurn.LOCAL_MAX_CHARS)
        assertTrue(text, text.startsWith("In the field now"))
    }

    @Test fun an_empty_field_gives_an_empty_block() {
        val blocks = ready(prepare(snapshot(fieldText = "  ", selected = null)))
        assertTrue(blocks.local.isEmpty)
        assertTrue(blocks.cloud.isEmpty)
    }
}
