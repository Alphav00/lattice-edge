package dev.lattice.edge.dream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProposalLineParserTest {
    private val up = "👍"
    private val ids = PromptIds(emoji = setOf(up), noteIds = setOf(1L, 2L, 3L), promoteNoteIds = setOf(7L))

    private fun parse(reply: String, kinds: Set<String> = ProposalKind.ALL.toSet(), max: Int = 10) =
        ProposalLineParser.parse(reply, ids, kinds, max)

    private fun reasons(r: ParseResult) = r.discarded.map { it.reason }

    @Test fun all_four_kinds_parse() {
        val r = parse("EMOJI|$up|means good\nMERGE|3, 1|one merged note\nDROP|2|stale\nPROMOTE|7|My title\nNONE\n\n")
        assertTrue(r.discarded.isEmpty())
        assertEquals(listOf("EMOJI_MEANING", "NOTE_MERGE", "NOTE_DROP", "PROMOTE_TO_WIKI"), r.accepted.map { it.kind })
        assertEquals(up, r.accepted[0].targetKey)
        assertEquals("1,3", r.accepted[1].targetKey)
        assertEquals(listOf(1L, 3L), r.accepted[1].noteIds)
        assertEquals("one merged note", r.accepted[1].payload)
        assertEquals(ProposalIdentity.identityHash("NOTE_DROP", "2", "stale"), r.accepted[2].identityHash)
    }

    @Test fun emoji_variation_selector_is_normalised_to_the_prompt_key() {
        val ids2 = PromptIds(emoji = setOf("❤"))
        val r = ProposalLineParser.parse("EMOJI|❤️|love", ids2)
        assertEquals(1, r.accepted.size)
        assertEquals("❤", r.accepted[0].targetKey)
    }

    @Test fun non_symbol_emoji_keys_parse_when_in_the_prompt() {
        val ids2 = PromptIds(emoji = setOf("ℹ", "‼‼"))
        val r = ProposalLineParser.parse("EMOJI|ℹ️|more info\nEMOJI|‼️‼️|urgent", ids2)
        assertTrue(r.discarded.isEmpty())
        assertEquals(listOf("ℹ", "‼‼"), r.accepted.map { it.targetKey })
    }

    @Test fun text_targets_are_still_bad_for_emoji_meaning() {
        val ids2 = PromptIds(emoji = setOf("a", "→", "1"))
        val r = ProposalLineParser.parse("EMOJI|a\uFE0F|x\nEMOJI|→|y\nEMOJI|1|z", ids2)
        assertTrue(r.accepted.isEmpty())
        assertEquals(List(3) { DiscardReason.BAD_TARGET }, reasons(r))
    }

    @Test fun payload_may_contain_bars() {
        val r = parse("DROP|1|a|b|c")
        assertEquals("a|b|c", r.accepted[0].payload)
    }

    @Test fun ids_not_in_the_prompt_are_discarded() {
        val r = parse("DROP|99|x\nMERGE|1,99|x\nEMOJI|🔥|fire\nPROMOTE|1|title")
        assertEquals(List(4) { DiscardReason.ID_NOT_IN_PROMPT }, reasons(r))
        assertTrue(r.accepted.isEmpty())
    }

    @Test fun malformed_lines_get_their_own_reasons() {
        val r = parse(
            listOf(
                "Sure! Here are my proposals:", // 1
                "SHRED|1|x", // 2
                "DROP|1", // 3
                "DROP|1|   ", // 4
                "DROP|abc|x", // 5
                "DROP|1,2|x", // 6
                "MERGE|1|x", // 7
                "MERGE|1,1|x", // 8
                "EMOJI|hello|x", // 9
                "DROP|-1|x", // 10
                "DROP|1|bad\u0007bell", // 11
                "DROP|0|x", // 12
            ).joinToString("\n"),
        )
        assertEquals(
            listOf(
                DiscardReason.NOT_A_PROPOSAL_LINE, DiscardReason.UNKNOWN_KIND, DiscardReason.WRONG_FIELD_COUNT, DiscardReason.EMPTY_PAYLOAD,
                DiscardReason.BAD_TARGET, DiscardReason.BAD_TARGET, DiscardReason.BAD_TARGET, DiscardReason.BAD_TARGET,
                DiscardReason.BAD_TARGET, DiscardReason.BAD_TARGET, DiscardReason.CONTROL_CHARACTERS, DiscardReason.BAD_TARGET,
            ),
            reasons(r),
        )
        assertEquals((1..12).toList(), r.discarded.map { it.lineNumber })
        assertTrue(r.accepted.isEmpty())
    }

    @Test fun length_caps() {
        val ok = parse("EMOJI|$up|" + "a".repeat(80))
        assertEquals(1, ok.accepted.size)
        assertEquals(DiscardReason.PAYLOAD_TOO_LONG, reasons(parse("EMOJI|$up|" + "a".repeat(81))).single())
        assertEquals(1, parse("MERGE|1,2|" + "a".repeat(500)).accepted.size)
        assertEquals(DiscardReason.PAYLOAD_TOO_LONG, reasons(parse("MERGE|1,2|" + "a".repeat(501))).single())
        assertEquals(DiscardReason.PAYLOAD_TOO_LONG, reasons(parse("DROP|1|" + "a".repeat(121))).single())
        assertEquals(DiscardReason.PAYLOAD_TOO_LONG, reasons(parse("PROMOTE|7|" + "a".repeat(121))).single())
    }

    @Test fun a_title_with_no_slug_letters_is_discarded() {
        assertEquals(DiscardReason.EMPTY_PAYLOAD, reasons(parse("PROMOTE|7|!!!")).single())
    }

    @Test fun kinds_can_be_switched_off() {
        val r = parse("EMOJI|$up|good\nDROP|1|stale", kinds = setOf(ProposalKind.NOTE_DROP))
        assertEquals(listOf(DiscardReason.KIND_NOT_ALLOWED), reasons(r))
        assertEquals(1, r.accepted.size)
    }

    @Test fun duplicates_and_the_cap() {
        val r = parse("DROP|1|stale\nDROP|1|  STALE \nDROP|2|a\nDROP|3|b", max = 2)
        assertEquals(2, r.accepted.size)
        assertEquals(listOf(DiscardReason.DUPLICATE_IN_RUN, DiscardReason.OVER_PROPOSAL_CAP), reasons(r))
        assertEquals(mapOf(DiscardReason.DUPLICATE_IN_RUN to 1, DiscardReason.OVER_PROPOSAL_CAP to 1), r.discardCounts)
    }

    @Test fun carriage_returns_and_padding_are_tolerated() {
        val r = parse("  DROP | 1 | stale  \r\nNONE\r\n")
        assertEquals(1, r.accepted.size)
        assertEquals("stale", r.accepted[0].payload)
    }

    @Test fun no_reply_means_no_proposals() {
        val r = parse("")
        assertTrue(r.accepted.isEmpty() && r.discarded.isEmpty())
    }
}
