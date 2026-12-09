package dev.lattice.edge.memory

import dev.lattice.edge.model.EngineId
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Emoji keys, lexicon entries and the reaction lines a chat turn carries (phase 1). */
class EmojiLexiconTest {
    private val now = Instant.parse("2026-12-09T12:00:00Z")

    private val thumbsUp = "\uD83D\uDC4D"
    private val thumbsDown = "\uD83D\uDC4E"
    private val heart = "\u2764"
    private val fire = "\uD83D\uDD25"
    private val mediumSkin = "\uD83C\uDFFD"

    private fun rec(
        key: String,
        value: JsonElement,
        namespace: String = EmojiLexicon.NAMESPACE,
        tags: List<String> = emptyList(),
        active: Boolean = true,
        status: MemoryVerificationStatus = MemoryVerificationStatus.VERIFIED,
        updatedAt: String = "2026-12-01T10:00:00Z",
    ) = MemoryRecord(
        recordId = "id-$namespace-$key",
        namespace = namespace,
        key = key,
        value = value,
        active = active,
        tags = tags,
        provenance = MemoryProvenance(MemorySourceType.EXPLICIT_USER_INPUT, EmojiLexicon.SOURCE_REF_USER, "user", "0".repeat(64)),
        verification = MemoryVerificationReceipt(status, "test", "0".repeat(64), updatedAt),
        createdAt = updatedAt,
        updatedAt = updatedAt,
    )

    private fun lex(key: String, meaning: String, effect: ReactionEffect = ReactionEffect.SIGNAL, tags: List<String> = emptyList(), active: Boolean = true) =
        rec(key, EmojiLexicon.value(meaning, effect, asked = 1), tags = tags, active = active)

    // Key normalisation

    @Test fun variation_selectors_are_removed_so_both_forms_are_one_key() {
        assertEquals(heart, EmojiKey.normalize("$heart\uFE0F"))
        assertEquals(heart, EmojiKey.normalize("$heart\uFE0E"))
        assertEquals(EmojiKey.normalize(heart), EmojiKey.normalize("  $heart\uFE0F "))
        // Inside a keycap sequence too.
        assertEquals("1\u20E3", EmojiKey.normalize("1\uFE0F\u20E3"))
    }

    @Test fun skin_tone_modifiers_stay_a_distinct_key() {
        val toned = EmojiKey.normalize(thumbsUp + mediumSkin)
        assertEquals(thumbsUp + mediumSkin, toned)
        assertNotEquals(EmojiKey.normalize(thumbsUp), toned)
    }

    @Test fun keys_are_nfc() {
        // A decomposed sequence and its composed form give one key.
        assertEquals(EmojiKey.normalize("\u00E9"), EmojiKey.normalize("e\u0301"))
    }

    @Test fun display_puts_the_emoji_selector_back_on_a_single_code_point() {
        assertEquals("$heart\uFE0F", EmojiKey.display(heart))
        assertEquals(thumbsUp + mediumSkin, EmojiKey.display(thumbsUp + mediumSkin))
        assertEquals("", EmojiKey.display(""))
    }

    @Test fun display_restores_the_selector_in_keycap_and_zwj_keys() {
        val keycapOne = EmojiKey.normalize("1\uFE0F\u20E3")
        assertEquals("1\u20E3", keycapOne)
        assertEquals("1\uFE0F\u20E3", EmojiKey.display(keycapOne))
        assertEquals("#\uFE0F\u20E3", EmojiKey.display("#\u20E3"))
        // Heart on fire and the rainbow flag: the text-default base gets U+FE0F before the ZWJ.
        assertEquals("$heart\uFE0F\u200D$fire", EmojiKey.display(EmojiKey.normalize("$heart\uFE0F\u200D$fire")))
        val whiteFlag = "\uD83C\uDFF3"
        val rainbow = "\uD83C\uDF08"
        assertEquals("$whiteFlag\uFE0F\u200D$rainbow", EmojiKey.display("$whiteFlag\u200D$rainbow"))
        // A woman runner: the trailing female sign gets it, the runner does not.
        val runner = "\uD83C\uDFC3"
        assertEquals("$runner\u200D\u2640\uFE0F", EmojiKey.display("$runner\u200D\u2640"))
        // Wide emoji-default sequences are unchanged.
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        assertEquals(family, EmojiKey.display(family))
    }

    @Test fun short_local_only_meanings_are_not_masked_for_open_webui() {
        val records = listOf(
            lex(thumbsUp, "good", tags = listOf("local-only")),
            lex(fire, "a private long meaning", tags = listOf("local-only")),
        )
        val blocks = MemoryContext.blocks(records, now, reactions = ReactionTurn(lexicon = true))
        assertFalse("good" in blocks.localOnlyValues)
        assertTrue("a private long meaning" in blocks.localOnlyValues)
        // "goodbye" in the history stays as it is.
        assertEquals("goodbye", blocks.redact("goodbye"))
    }

    @Test fun only_emoji_can_be_reactions() {
        assertTrue(EmojiKey.looksLikeEmoji(thumbsUp))
        assertTrue(EmojiKey.looksLikeEmoji("$heart\uFE0F"))
        assertTrue(EmojiKey.looksLikeEmoji(thumbsUp + mediumSkin))
        assertTrue(EmojiKey.looksLikeEmoji("\uD83C\uDDE9\uD83C\uDDEA")) // a flag
        assertTrue(EmojiKey.looksLikeEmoji("1\uFE0F\u20E3")) // keycap 1
        assertFalse(EmojiKey.looksLikeEmoji(""))
        assertFalse(EmojiKey.looksLikeEmoji("   "))
        assertFalse(EmojiKey.looksLikeEmoji("ok"))
        assertFalse(EmojiKey.looksLikeEmoji("a$thumbsUp"))
        assertFalse(EmojiKey.looksLikeEmoji("$thumbsUp $thumbsDown"))
        assertFalse(EmojiKey.looksLikeEmoji(thumbsUp.repeat(17)))
    }

    // Entries

    @Test fun entry_reads_meaning_effect_and_asked() {
        val e = EmojiLexicon.entryOf(lex("$heart\uFE0F", "love it", ReactionEffect.RETRY))!!
        assertEquals(heart, e.emoji)
        assertEquals("love it", e.meaning)
        assertEquals(ReactionEffect.RETRY, e.effect)
        assertEquals(1, e.asked)
        assertFalse(e.localOnly)
        assertTrue(EmojiLexicon.entryOf(lex(heart, "x", tags = listOf("Local_Only")))!!.localOnly)
    }

    @Test fun entry_is_null_off_namespace_or_without_a_meaning_and_unknown_effects_read_as_signal() {
        assertNull(EmojiLexicon.entryOf(rec(heart, EmojiLexicon.value("x", ReactionEffect.SIGNAL, 0), namespace = "user")))
        assertNull(EmojiLexicon.entryOf(rec(heart, JsonPrimitive("love it"))))
        assertNull(EmojiLexicon.entryOf(rec(heart, buildJsonObject { put("effect", "signal") })))
        val later = EmojiLexicon.entryOf(rec(heart, buildJsonObject { put("meaning", "m"); put("effect", "dance") }))!!
        assertEquals(ReactionEffect.SIGNAL, later.effect)
        assertEquals(0, later.asked)
    }

    @Test fun value_has_exactly_meaning_effect_and_asked() {
        val v = EmojiLexicon.value("  good answer ", ReactionEffect.PROPOSE_MEMORY, asked = -2) as JsonObject
        assertEquals(setOf("meaning", "effect", "asked"), v.keys)
        assertEquals("good answer", (v["meaning"] as JsonPrimitive).content)
        assertEquals("propose_memory", (v["effect"] as JsonPrimitive).content)
        assertEquals("0", (v["asked"] as JsonPrimitive).content)
    }

    @Test fun asks_stop_after_three_skips_and_never_for_a_known_emoji() {
        assertTrue(EmojiLexicon.shouldAsk(hasEntry = false, asks = 0))
        assertTrue(EmojiLexicon.shouldAsk(hasEntry = false, asks = 2))
        assertFalse(EmojiLexicon.shouldAsk(hasEntry = false, asks = 3))
        assertFalse(EmojiLexicon.shouldAsk(hasEntry = true, asks = 0))
    }

    @Test fun every_emoji_gets_three_suggestions() {
        assertEquals(3, EmojiLexicon.suggestions(thumbsUp).size)
        assertEquals(EmojiLexicon.suggestions(heart), EmojiLexicon.suggestions("$heart\uFE0F"))
        assertEquals(3, EmojiLexicon.suggestions("\uD83E\uDD84").size) // unicorn: generic
    }

    @Test fun defaults_are_five_and_only_signal_and_retry_run_in_phase_one() {
        assertEquals(5, EmojiLexicon.DEFAULTS.size)
        assertEquals(setOf(ReactionEffect.SIGNAL, ReactionEffect.RETRY), ReactionEffect.entries.filter { it.available }.toSet())
        EmojiLexicon.DEFAULTS.forEach { assertEquals(it.emoji, EmojiKey.normalize(it.emoji)) }
    }

    // Lexicon lines

    @Test fun lexicon_line_lists_entries_most_used_first() {
        val records = listOf(lex(thumbsUp, "good answer"), lex(thumbsDown, "bad answer"), lex(fire, "more like this"))
        val line = MemoryContext.lexiconLines(records, now, includeLocalOnly = true, useCounts = mapOf(fire to 5, thumbsDown to 2))
        assertEquals("Chi's reactions: $fire = more like this; $thumbsDown = bad answer; $thumbsUp = good answer", line)
    }

    @Test fun lexicon_line_stays_within_its_cap_with_whole_entries() {
        val records = (0 until 40).map { i -> lex(String(Character.toChars(0x1F600 + i)), "meaning number $i that is fairly long") }
        val line = MemoryContext.lexiconLines(records, now, includeLocalOnly = true)
        assertTrue(line.length <= MemoryContext.LEXICON_MAX_CHARS)
        assertTrue(line.startsWith(MemoryContext.LEXICON_PREFIX))
        // Every entry in the line is complete.
        line.removePrefix(MemoryContext.LEXICON_PREFIX).split("; ").forEach { part ->
            assertTrue(part, Regex(".+ = meaning number \\d+ that is fairly long").matches(part))
        }
        val small = MemoryContext.lexiconLines(records, now, includeLocalOnly = true, maxChars = 10)
        assertEquals("", small)
    }

    @Test fun lexicon_line_skips_tombstones_no_ai_unverified_and_other_namespaces() {
        val records = listOf(
            lex(thumbsUp, "good answer"),
            lex(thumbsDown, "gone", active = false),
            lex(fire, "hidden", tags = listOf("no-ai")),
            rec(heart, EmojiLexicon.value("unverified", ReactionEffect.SIGNAL, 0), status = MemoryVerificationStatus.UNVERIFIED),
            rec("pref", JsonPrimitive("user record"), namespace = "user"),
        )
        assertEquals("Chi's reactions: $thumbsUp = good answer", MemoryContext.lexiconLines(records, now, includeLocalOnly = true))
    }

    @Test fun local_only_entries_are_left_out_for_open_webui() {
        val records = listOf(lex(thumbsUp, "good answer"), lex(fire, "private-meaning-xyz", tags = listOf("local-only")))
        val local = MemoryContext.lexiconLines(records, now, includeLocalOnly = true)
        val cloud = MemoryContext.lexiconLines(records, now, includeLocalOnly = false)
        assertTrue("private-meaning-xyz" in local)
        assertFalse("private-meaning-xyz" in cloud)
        assertTrue("good answer" in cloud)

        val blocks = MemoryContext.blocks(records, now, reactions = ReactionTurn(lexicon = true))
        assertTrue("private-meaning-xyz" in blocks.local.text)
        assertTrue("private-meaning-xyz" in blocks.nano.text)
        assertFalse("private-meaning-xyz" in blocks.cloud.text)
        assertEquals(blocks.cloud, blocks.forEngine(EngineId.OWUI))
        assertEquals(2, blocks.local.lexiconUsed)
        assertEquals(1, blocks.cloud.lexiconUsed)
        // And a quote of it in an earlier on-device reply is masked for Open WebUI.
        assertTrue("private-meaning-xyz" in blocks.localOnlyValues)
    }

    @Test fun last_reaction_line() {
        assertEquals("Chi reacted $thumbsDown to your last reply.", MemoryContext.lastReactionLine(listOf(thumbsDown)))
        assertEquals("Chi reacted $thumbsDown $fire to your last reply.", MemoryContext.lastReactionLine(listOf(thumbsDown, fire, thumbsDown)))
        assertNull(MemoryContext.lastReactionLine(emptyList()))
        assertNull(MemoryContext.lastReactionLine(listOf(" ")))
    }

    // Blocks

    @Test fun no_reactions_leaves_blocks_as_before() {
        val records = listOf(rec("name", JsonPrimitive("Chi"), namespace = "user"), lex(thumbsUp, "good answer"))
        val plain = MemoryContext.blocks(records, now)
        assertEquals(plain, MemoryContext.blocks(records, now, reactions = null))
        assertFalse(plain.local.text.contains(MemoryContext.LEXICON_PREFIX))
        assertEquals(1, plain.local.used)
    }

    @Test fun reactions_follow_the_records_and_alone_still_make_a_block() {
        val user = rec("name", JsonPrimitive("Chi"), namespace = "user")
        val turn = ReactionTurn(lexicon = true, lastReaction = listOf(thumbsDown))
        val both = MemoryContext.blocks(listOf(user, lex(thumbsUp, "good answer")), now, reactions = turn)
        assertEquals(
            "${MemoryContext.HEADER}\n- name: Chi\n\nChi's reactions: $thumbsUp = good answer\nChi reacted $thumbsDown to your last reply.",
            both.local.text,
        )
        assertEquals(1, both.local.used)
        assertTrue(both.lastReaction)

        val alone = MemoryContext.blocks(emptyList(), now, reactions = ReactionTurn(lexicon = false, lastReaction = listOf(thumbsDown)))
        assertFalse(alone.local.isEmpty)
        assertEquals("Chi reacted $thumbsDown to your last reply.", alone.cloud.text)
        assertEquals(0, alone.local.used)

        val nothing = MemoryContext.blocks(emptyList(), now, reactions = ReactionTurn(lexicon = true))
        assertTrue(nothing.local.isEmpty)
        assertFalse(nothing.lastReaction)
    }

    @Test fun reaction_lines_count_toward_each_block_cap() {
        val users = (0 until 60).map { i -> rec("k$i", JsonPrimitive("value number $i padded out a little"), namespace = "user") }
        val lexicon = (0 until 40).map { i -> lex(String(Character.toChars(0x1F600 + i)), "meaning number $i that is fairly long") }
        val turn = ReactionTurn(lexicon = true, lastReaction = listOf(thumbsDown))
        val b = MemoryContext.blocks(users + lexicon, now, reactions = turn)
        assertTrue(b.nano.text.length <= MemoryContext.NANO_MAX_CHARS)
        assertTrue(b.local.text.length <= MemoryContext.LOCAL_MAX_CHARS)
        assertTrue(b.cloud.text.length <= MemoryContext.CLOUD_MAX_CHARS)
        assertTrue(b.nano.text.endsWith("Chi reacted $thumbsDown to your last reply."))
        // Records gave way to the reaction lines.
        assertTrue(b.nano.used < MemoryContext.blocks(users, now).nano.used)
        assertTrue(b.nano.omitted > 0)
    }
}
