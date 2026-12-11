package dev.lattice.edge.screen

import dev.lattice.edge.ime.SensitivityGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenRedactorTest {
    private fun snap(
        host: String? = "com.news.app",
        nodes: List<ScreenNode> = emptyList(),
        focused: FocusedField? = null,
    ) = ScreenSnapshot(ScreenSource.ACCESSIBILITY, host, "News", "Headlines", nodes, focused)

    private fun t(text: String, editable: Boolean = false, password: Boolean = false, sensitive: Boolean = false, focused: Boolean = false) =
        ScreenNode(text, editable = editable, password = password, sensitive = sensitive, focused = focused)

    private fun ok(s: ScreenSnapshot, neverAi: Set<String> = emptySet(), deny: Set<String> = ScreenDenyList.DEFAULT): ScreenRedaction.Ok =
        ScreenRedactor.redact(s, neverAi, "dev.lattice.edge", deny) as ScreenRedaction.Ok

    private fun texts(r: ScreenRedaction.Ok) = r.snapshot.nodes.map { it.text }

    private fun refusal(s: ScreenSnapshot, neverAi: Set<String> = emptySet(), deny: Set<String> = ScreenDenyList.DEFAULT) =
        (ScreenRedactor.redact(s, neverAi, "dev.lattice.edge", deny) as ScreenRedaction.Refused).reason

    @Test fun null_host_is_refused() = assertEquals(ScreenRefusal.NO_HOST, refusal(snap(host = null, nodes = listOf(t("a")))))

    @Test fun blank_host_is_refused() = assertEquals(ScreenRefusal.NO_HOST, refusal(snap(host = "  ")))

    @Test fun own_package_is_refused() = assertEquals(ScreenRefusal.OWN_APP, refusal(snap(host = "dev.lattice.edge")))

    @Test fun never_ai_host_is_refused() =
        assertEquals(ScreenRefusal.NEVER_AI, refusal(snap(host = "com.secret"), neverAi = setOf("com.secret")))

    @Test fun deny_listed_host_is_refused_and_the_list_is_editable() {
        assertEquals(ScreenRefusal.DENY_LIST, refusal(snap(host = "com.bitwarden.vault")))
        assertEquals(ScreenRefusal.DENY_LIST, refusal(snap(host = "com.chase.sig.android")))
        // A user list replaces the default: the bank is allowed again, the new entry is not.
        val mine = ScreenDenyList.parse("# mine\ncom.mybank.*\n\n")
        assertTrue(ScreenRedactor.redact(snap(host = "com.chase.sig.android", nodes = listOf(t("hi"))), emptySet(), "x", mine) is ScreenRedaction.Ok)
        assertEquals(ScreenRefusal.DENY_LIST, refusal(snap(host = "com.mybank.app"), deny = mine))
        assertEquals(ScreenRefusal.DENY_LIST, refusal(snap(host = "com.mybank"), deny = mine))
    }

    @Test fun prefix_entry_does_not_match_a_longer_sibling() {
        assertFalse(ScreenDenyList.matches(setOf("com.td.*"), "com.tdx.app"))
        assertTrue(ScreenDenyList.matches(setOf("com.td.*"), "com.td.app"))
    }

    @Test fun focused_password_field_refuses_the_whole_snapshot() {
        val s = snap(nodes = listOf(t("Sign in")), focused = FocusedField(inputType = 0x81, password = true))
        assertEquals(ScreenRefusal.SENSITIVE_FIELD, refusal(s))
    }

    @Test fun focused_password_input_type_refuses_without_the_flag() {
        val s = snap(focused = FocusedField(inputType = 0x1 or SensitivityGate.TYPE_TEXT_VARIATION_PASSWORD))
        assertEquals(ScreenRefusal.SENSITIVE_FIELD, refusal(s))
    }

    @Test fun focused_no_personalized_learning_field_refuses() {
        val s = snap(focused = FocusedField(inputType = 0x1, imeOptions = SensitivityGate.IME_FLAG_NO_PERSONALIZED_LEARNING))
        assertEquals(ScreenRefusal.SENSITIVE_FIELD, refusal(s))
    }

    @Test fun focused_plain_text_field_does_not_refuse() {
        val s = snap(nodes = listOf(t("hello")), focused = FocusedField(inputType = 0x1))
        assertEquals(listOf("hello"), texts(ok(s)))
    }

    @Test fun password_sensitive_and_focused_editable_nodes_are_dropped() {
        val r = ok(
            snap(
                nodes = listOf(
                    t("Welcome"), t("hunter2", password = true), t("4111 card owner", sensitive = true),
                    t("draft message", editable = true, focused = true), t("other field", editable = true), t("Bye"),
                ),
            ),
        )
        assertEquals(listOf("Welcome", "other field", "Bye"), texts(r))
        assertEquals(3, r.dropped)
    }

    @Test fun card_numbers_are_masked() {
        val r = ok(snap(nodes = listOf(t("Card 4111 1111 1111 1111 ok"), t("acct 4111-1111-1111-1111"), t("4111111111111111"))))
        assertEquals(listOf("Card [number] ok", "acct [number]", "[number]"), texts(r))
    }

    @Test fun ssn_shaped_ids_are_masked() = assertEquals(listOf("id [id]"), texts(ok(snap(nodes = listOf(t("id 123-45-6789"))))))

    @Test fun one_time_codes_are_masked() {
        val r = ok(snap(nodes = listOf(t("483921"), t("Code: 123 456"), t("Your verification code is 482913"), t("PIN 4821"))))
        assertEquals(listOf("[code]", "Code: [code]", "Your verification code is [code]", "PIN [code]"), texts(r))
        assertEquals(listOf("[code]"), texts(ok(snap(nodes = listOf(t("123 456"))))))
    }

    @Test fun dates_prices_and_times_are_not_masked() {
        val nodes = listOf(
            "Published 2026-12-09", "Total $1234.50", "Posted 12:30 on 09/12/2026", "Version 3.14.159", "Open 24 hours", "Call us 5 pm",
        )
        assertEquals(nodes, texts(ok(snap(nodes = nodes.map { t(it) }))))
    }

    @Test fun digits_next_to_a_code_word_but_part_of_a_price_are_kept() {
        assertEquals(listOf("Security deposit $1,500.00"), texts(ok(snap(nodes = listOf(t("Security deposit $1,500.00"))))))
    }

    @Test fun one_time_codes_next_to_a_dot_dash_or_colon_are_masked_in_a_messages_snapshot() {
        val nodes = listOf(
            "Your Uber code is 4821. Never share this code.",
            "G-482913 is your Google verification code.",
            "code:739104",
        )
        val out = texts(ok(snap(host = "com.google.android.apps.messaging", nodes = nodes.map { t(it) })))
        assertEquals(
            listOf("Your Uber code is [code]. Never share this code.", "G-[code] is your Google verification code.", "code:[code]"),
            out,
        )
        out.forEach { assertFalse(it, it.any { c -> c.isDigit() }) }
    }

    @Test fun decimals_and_dates_next_to_a_code_word_are_not_masked() {
        val nodes = listOf("Security deposit 1,500.00", "PIN hint 3.1415", "Security code expires 2026-12-11")
        assertEquals(nodes, texts(ok(snap(host = "com.google.android.apps.messaging", nodes = nodes.map { t(it) }))))
    }

    @Test fun digit_runs_before_trailing_punctuation_next_to_a_code_word_are_masked_fail_closed() {
        val nodes = listOf("Security update in 2026.", "Security deposit \$1500.")
        assertEquals(
            listOf("Security update in [code].", "Security deposit \$[code]."),
            texts(ok(snap(host = "com.google.android.apps.messaging", nodes = nodes.map { t(it) }))),
        )
    }

    @Test fun whitespace_empty_and_duplicates_are_normalised_in_order() {
        val r = ok(snap(nodes = listOf(t("  A\n\tB  "), t("   "), t(""), t("A B"), t("C"), t("A B"))))
        assertEquals(listOf("A B", "C"), texts(r))
    }

    @Test fun long_nodes_are_cut_without_splitting_a_surrogate_pair() {
        val long = "a".repeat(ScreenRedactor.NODE_MAX_CHARS - 2) + "😀" + "tail"
        val out = texts(ok(snap(nodes = listOf(t(long))))).single()
        assertTrue(out.length <= ScreenRedactor.NODE_MAX_CHARS)
        assertTrue(out.endsWith("…"))
        assertFalse(out.dropLast(1).last().isHighSurrogate())
    }

    @Test fun same_input_gives_identical_output() {
        val s = snap(nodes = listOf(t("x  y"), t("123456"), t("z")))
        assertEquals(ok(s), ok(s))
    }

    @Test fun masking_also_covers_the_window_title() {
        val r = ok(snap(nodes = listOf(t("a"))).copy(windowTitle = "Order 4111 1111 1111 1111"))
        assertEquals("Order [number]", r.snapshot.windowTitle)
    }
}
