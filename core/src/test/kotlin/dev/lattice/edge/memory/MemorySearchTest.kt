package dev.lattice.edge.memory

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MemorySearchTest {
    private val now = Instant.parse("2026-12-14T01:00:00Z")
    private val sig = "embedding_gemma_v2/768"

    private fun rec(n: Int, value: String, tags: List<String> = emptyList(), updated: String = "2026-12-1${n}T00:00:00Z"): MemoryRecord {
        val v = JsonPrimitive(value)
        val key = "k$n"
        return MemoryRecord(
            recordId = "mem_search_test_$n", namespace = "user", key = key, value = v, tags = tags,
            provenance = MemoryProvenance(
                MemorySourceType.EXPLICIT_USER_INPUT, "test", "tester",
                MemoryCanonicalizer.computeRecordStateHash("user", key, v, 1, true, tags, null),
            ),
            verification = MemoryVerificationReceipt(MemoryVerificationStatus.VERIFIED, "test", "0".repeat(64), "2026-12-10T00:00:00Z"),
            createdAt = updated, updatedAt = updated,
        )
    }

    private fun other(id: String, namespace: String, key: String, v: JsonElement, tags: List<String>, updated: String = "2026-12-12T00:00:00Z") = MemoryRecord(
        recordId = id, namespace = namespace, key = key, value = v, tags = tags,
        provenance = MemoryProvenance(
            MemorySourceType.EXPLICIT_USER_INPUT, "test", "tester",
            MemoryCanonicalizer.computeRecordStateHash(namespace, key, v, 1, true, tags, null),
        ),
        verification = MemoryVerificationReceipt(MemoryVerificationStatus.VERIFIED, "test", "0".repeat(64), "2026-12-10T00:00:00Z"),
        createdAt = updated, updatedAt = updated,
    )

    private fun page(n: Int, title: String, body: String, updated: String = "2026-12-1${n}T00:00:00Z") =
        other("mem_search_page_$n", MemoryWiki.NAMESPACE, MemoryWiki.slugify(title), MemoryWiki.value(title, body), listOf(MemoryWiki.TAG_IN_CHAT), updated)

    private fun lex(n: Int, emoji: String, meaning: String) =
        other("mem_search_lex_$n", EmojiLexicon.NAMESPACE, emoji, EmojiLexicon.value(meaning, ReactionEffect.SIGNAL, 1), emptyList())

    private fun vec(r: MemoryRecord, vararg f: Float) = MemoryVector(MemorySearch.stamp(r, sig), f)

    @Test fun cosine_handles_equal_opposite_and_bad_input() {
        assertEquals(1f, MemorySearch.cosine(floatArrayOf(1f, 2f), floatArrayOf(2f, 4f)), 1e-6f)
        assertEquals(-1f, MemorySearch.cosine(floatArrayOf(1f, 0f), floatArrayOf(-3f, 0f)), 1e-6f)
        assertEquals(0f, MemorySearch.cosine(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 1e-6f)
        assertEquals(0f, MemorySearch.cosine(floatArrayOf(), floatArrayOf()), 0f)
        assertEquals(0f, MemorySearch.cosine(floatArrayOf(1f), floatArrayOf(1f, 2f)), 0f)
        assertEquals(0f, MemorySearch.cosine(floatArrayOf(0f, 0f), floatArrayOf(1f, 2f)), 0f)
        assertEquals(0f, MemorySearch.cosine(floatArrayOf(Float.NaN, 1f), floatArrayOf(1f, 2f)), 0f)
    }

    @Test fun a_changed_record_or_model_makes_its_vector_stale() {
        val a = rec(1, "tea")
        val b = rec(2, "coffee")
        val index = mapOf(a.recordId to vec(a, 1f, 0f))
        assertEquals(listOf(b), MemorySearch.stale(listOf(a, b), index, sig))
        val edited = rec(1, "green tea")
        assertEquals(listOf(edited, b), MemorySearch.stale(listOf(edited, b), index, sig))
        assertEquals(listOf(a, b), MemorySearch.stale(listOf(a, b), index, "embedding_gemma_v3/768"))
        assertEquals(1, MemorySearch.stale(listOf(edited, b), index, sig, limit = 1).size)
        assertTrue(MemorySearch.relevance(listOf(edited), index, sig, floatArrayOf(1f, 0f)).isEmpty())
    }

    @Test fun rerank_moves_matches_up_and_keeps_pinned_first() {
        val pinned = rec(1, "pinned fact", tags = listOf("pinned"))
        val newest = rec(4, "newest")
        val middle = rec(3, "middle")
        val oldest = rec(2, "oldest")
        val picked = listOf(pinned, newest, middle, oldest)
        val isPinned = { r: MemoryRecord -> "pinned" in r.tags }
        val scores = mapOf(pinned.recordId to 0.1f, newest.recordId to 0.2f, middle.recordId to 0.5f, oldest.recordId to 0.9f)
        // #483: MIN_SCORE is a hard floor; below-threshold and unscored records are not backfilled.
        assertEquals(listOf(pinned, oldest, middle), MemorySearch.rerank(picked, scores, isPinned))
        assertSame(picked, MemorySearch.rerank(picked, null, isPinned))
        assertSame(picked, MemorySearch.rerank(picked, emptyMap(), isPinned))
        assertEquals(listOf(pinned), MemorySearch.rerank(picked, mapOf(newest.recordId to 0.29f), isPinned))
        assertEquals(listOf(pinned, oldest), MemorySearch.rerank(picked, mapOf(oldest.recordId to 0.4f), isPinned))
    }

    @Test fun the_block_shows_the_matching_record_when_the_cap_would_drop_it() {
        val filler = (0 until 20).map { rec(9, "x".repeat(190), updated = "2026-12-13T00:00:${10 + it}Z").copy(recordId = "mem_search_fill_$it", key = "fill$it") }
        val old = rec(1, "Chi's dog is called Juno", updated = "2026-12-01T00:00:00Z")
        val all = filler + old
        val plain = MemoryContext.blocks(all, now)
        assertFalse(plain.local.text.contains("Juno"))
        val ranked = MemoryContext.blocks(all, now, relevance = mapOf(old.recordId to 0.8f))
        assertTrue(ranked.local.text.contains("Juno"))
        assertTrue(ranked.nano.text.contains("Juno"))
        assertEquals(plain.local.text, MemoryContext.blocks(all, now, relevance = emptyMap()).local.text)
    }

    @Test fun eligible_matches_what_a_block_may_show() {
        val shown = rec(1, "shown")
        val hidden = rec(2, "hidden", tags = listOf("no-ai"))
        val other = rec(3, "other").copy(namespace = "wiki")
        assertEquals(listOf(shown), MemoryContext.eligible(listOf(shown, hidden, other), now))
    }

    @Test fun index_file_round_trips_and_rejects_damage() {
        val a = rec(1, "tea")
        val index = linkedMapOf(a.recordId to vec(a, 0.25f, -1.5f, 3f))
        val bytes = MemorySearch.encode(index)
        val back = MemorySearch.decode(bytes)
        assertEquals(setOf(a.recordId), back.keys)
        assertEquals(index.getValue(a.recordId).stamp, back.getValue(a.recordId).stamp)
        assertTrue(index.getValue(a.recordId).values.contentEquals(back.getValue(a.recordId).values))
        assertTrue(MemorySearch.decode(bytes.copyOf(bytes.size - 3)).isEmpty())
        assertTrue(MemorySearch.decode(ByteArray(0)).isEmpty())
        assertTrue(MemorySearch.decode(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)).isEmpty())
    }

    @Test fun prune_drops_vectors_of_removed_records() {
        val a = rec(1, "tea")
        val b = rec(2, "coffee")
        val index = mapOf(a.recordId to vec(a, 1f), b.recordId to vec(b, 1f))
        assertEquals(setOf(a.recordId), MemorySearch.prune(listOf(a), index).keys)
    }

    @Test fun doc_text_is_one_bounded_line() {
        val long = rec(1, "a\nb " + "z".repeat(900))
        val text = MemorySearch.docText(long)
        assertTrue(text.startsWith("k1: a b "))
        assertEquals(MemorySearch.MAX_TEXT_CHARS, text.length)
        assertFalse(text.contains('\n'))
    }

    @Test fun searchable_adds_in_chat_pages_and_lexicon_entries_after_the_records() {
        val fact = rec(1, "Chi's dog is called Juno")
        val inChat = page(2, "Garden plan", "Water the tomatoes every second evening.")
        val notInChat = page(3, "Drafts", "Not for chat").copy(tags = emptyList())
        val entry = lex(1, "\uD83D\uDD25", "excellent, save this")
        assertEquals(listOf(fact, inChat, entry), MemoryContext.searchable(listOf(entry, notInChat, inChat, fact), now))
    }

    @Test fun pages_and_entries_embed_their_own_text_and_title() {
        val p = page(2, "Garden plan", "Water the tomatoes\nevery second evening.")
        assertEquals("Garden plan: Water the tomatoes every second evening.", MemorySearch.docText(p))
        assertEquals("Garden plan", MemorySearch.titleOf(p))
        val e = lex(1, "\uD83D\uDD25", "excellent, save this")
        assertEquals("\uD83D\uDD25 = excellent, save this", MemorySearch.docText(e))
        assertEquals("\uD83D\uDD25", MemorySearch.titleOf(e))
        assertEquals("k1: tea", MemorySearch.docText(rec(1, "tea")))
    }

    @Test fun a_matching_wiki_page_shows_when_the_cap_would_drop_it() {
        // Newer pages fill Nano's block; the old page that answers the question moves up.
        val filler = (0 until 8).map { page(9, "Filler $it", "y".repeat(150), updated = "2026-12-13T00:00:${10 + it}Z").copy(recordId = "mem_search_fillpage_$it") }
        val old = page(1, "Bread recipe", "500 g flour, 350 g water, 10 g salt.", updated = "2026-12-01T00:00:00Z")
        val all = filler + old
        assertFalse(MemoryContext.blocks(all, now).nano.text.contains("Bread recipe"))
        val ranked = MemoryContext.blocks(all, now, relevance = mapOf(old.recordId to 0.54f))
        assertTrue(ranked.nano.text.contains("Bread recipe"))
        assertEquals(MemoryContext.blocks(all, now).local.text, MemoryContext.blocks(all, now, relevance = emptyMap()).local.text)
    }

    @Test fun a_matching_lexicon_entry_goes_ahead_of_more_used_ones() {
        val entries = (0 until 12).map { lex(it, "e$it", "meaning number $it ".repeat(3).trim()) }
        val asked = entries.last()
        val counts = entries.dropLast(1).associate { it.key to 5 }
        val turn = ReactionTurn(lexicon = true, useCounts = counts)
        val plain = MemoryContext.blocks(entries, now, reactions = turn)
        assertFalse(plain.local.text.contains("e11 ="))
        val ranked = MemoryContext.blocks(entries, now, reactions = turn, relevance = mapOf(asked.recordId to 0.41f))
        assertTrue(ranked.local.text.contains("e11 ="))
    }
}
