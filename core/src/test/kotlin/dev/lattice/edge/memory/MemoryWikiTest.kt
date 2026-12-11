package dev.lattice.edge.memory

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MemoryWikiTest {
    private val now = Instant.parse("2026-12-09T12:00:00Z")

    private fun rec(
        key: String,
        value: JsonElement,
        namespace: String = "user",
        tags: List<String> = emptyList(),
        updatedAt: String = "2026-12-01T10:00:00Z",
    ) = MemoryRecord(
        recordId = "id-$namespace-$key",
        namespace = namespace,
        key = key,
        value = value,
        tags = tags,
        provenance = MemoryProvenance(MemorySourceType.EXPLICIT_USER_INPUT, "test", "user", "0".repeat(64)),
        verification = MemoryVerificationReceipt(MemoryVerificationStatus.VERIFIED, "test", "0".repeat(64), updatedAt),
        createdAt = updatedAt,
        updatedAt = updatedAt,
    )

    private fun page(
        slug: String,
        title: String,
        body: String,
        tags: List<String> = listOf(MemoryWiki.TAG_IN_CHAT),
        updatedAt: String = "2026-12-01T10:00:00Z",
    ) = rec(slug, MemoryWiki.value(title, body), namespace = MemoryWiki.NAMESPACE, tags = tags, updatedAt = updatedAt)

    private fun fact(key: String, value: String, tags: List<String> = emptyList()) = rec(key, JsonPrimitive(value), tags = tags)

    // [[slug]] links

    @Test fun links_are_slugified_in_order_without_repeats() {
        val body = "See [[Garden Plan]] and [[recipes]], then [[garden-plan]] again and [[ Tea & Coffee ]]."
        assertEquals(listOf("garden-plan", "recipes", "tea-coffee"), MemoryWiki.links(body))
    }

    @Test fun link_label_after_a_bar_is_ignored_and_bad_links_are_skipped() {
        assertEquals(listOf("trips"), MemoryWiki.links("[[trips|our trips]] [[]] [[!!!]] [single] [[two\nlines]]"))
    }

    @Test fun slugs() {
        assertEquals("garden-plan", MemoryWiki.slugify("  Garden   Plan! "))
        assertEquals("", MemoryWiki.slugify("***"))
        assertEquals(MemoryWiki.SLUG_MAX_CHARS, MemoryWiki.slugify("a".repeat(100)).length)
        assertTrue(MemoryWiki.isValidSlug("garden-plan-2"))
        assertFalse(MemoryWiki.isValidSlug("Garden"))
        assertFalse(MemoryWiki.isValidSlug("-garden"))
        assertFalse(MemoryWiki.isValidSlug("garden--plan"))
        assertFalse(MemoryWiki.isValidSlug(""))
    }

    @Test fun page_value_round_trips_and_stores_links() {
        val r = page("garden", "Garden", "Plant [[tomatoes]] in May.", tags = listOf("In_Chat", "local-only"))
        val links = (r.value as kotlinx.serialization.json.JsonObject)["links"] as JsonArray
        assertEquals(listOf(JsonPrimitive("tomatoes")), links.toList())
        val p = MemoryWiki.pageOf(r)!!
        assertEquals("garden", p.slug)
        assertEquals("Garden", p.title)
        assertEquals(listOf("tomatoes"), p.links)
        assertTrue(p.inChat)
        assertTrue(p.localOnly)
        assertNull(MemoryWiki.pageOf(fact("garden", "not a page")))
    }

    // Context

    @Test fun in_chat_pages_render_as_title_and_excerpt() {
        val b = MemoryContext.blocks(listOf(page("garden", "Garden", "Plant tomatoes\nin May.")), now)
        assertEquals("${MemoryContext.HEADER}\n- Garden: Plant tomatoes in May.", b.local.text)
        assertEquals(1, b.local.used)
        assertEquals(1, b.local.wikiUsed)
    }

    @Test fun pages_without_the_in_chat_tag_or_tagged_no_ai_stay_out() {
        val b = MemoryContext.blocks(
            listOf(
                page("off", "Off", "not in chat", tags = emptyList()),
                page("hidden", "Hidden", "no ai", tags = listOf(MemoryWiki.TAG_IN_CHAT, "no-ai")),
            ),
            now,
        )
        assertTrue(b.local.isEmpty)
    }

    @Test fun excerpt_is_the_first_200_chars_of_the_body() {
        val body = "x".repeat(500)
        val line = MemoryContext.blocks(listOf(page("long", "Long", body)), now).local.text.lines().last()
        val excerpt = line.removePrefix("- Long: ")
        assertEquals(MemoryWiki.EXCERPT_MAX_CHARS, excerpt.length)
        assertEquals(200, MemoryWiki.EXCERPT_MAX_CHARS)
        assertTrue(excerpt.endsWith("…"))
        assertEquals("short", MemoryWiki.excerpt("short"))
    }

    @Test fun pinned_facts_then_wiki_pages_then_other_facts() {
        val b = MemoryContext.blocks(
            listOf(
                fact("other", "plain fact"),
                page("garden", "Garden", "tomatoes"),
                fact("pin", "pinned fact", tags = listOf("pinned")),
            ),
            now,
        )
        assertEquals(
            "${MemoryContext.HEADER}\n- pin: pinned fact\n- Garden: tomatoes\n- other: plain fact",
            b.local.text,
        )
    }

    @Test fun overflow_keeps_pinned_then_lexicon_then_wiki_then_other_facts() {
        val pinned = fact("pin", "p".repeat(150), tags = listOf("pinned"))
        val wiki = (0 until 10).map { page("page-$it", "Page $it", "w".repeat(180), updatedAt = "2026-12-0${(it % 9) + 1}T10:00:00Z") }
        val others = (0 until 10).map { fact("k$it", "o".repeat(150)) }
        val lexicon = rec("👍", EmojiLexicon.value("good answer", ReactionEffect.SIGNAL, 0), namespace = EmojiLexicon.NAMESPACE)
        val b = MemoryContext.blocks(listOf(pinned, lexicon) + wiki + others, now, reactions = ReactionTurn(lexicon = true))
        val nano = b.nano
        assertTrue(nano.text.length <= MemoryContext.NANO_MAX_CHARS)
        val lines = nano.text.lines()
        assertTrue(lines[1].startsWith("- pin: "))
        assertEquals(1, nano.lexiconUsed)
        assertTrue(nano.text.endsWith("${MemoryContext.LEXICON_PREFIX}👍 = good answer"))
        assertTrue(nano.wikiUsed > 0)
        // Wiki pages fill the room before any other fact.
        assertTrue(lines.none { it.startsWith("- k") })
        assertEquals(1 + nano.wikiUsed, nano.used)
        assertEquals(21 - nano.used, nano.omitted)
        // The roomier local block reaches other facts only after every wiki page.
        val local = b.local
        assertEquals(10, local.wikiUsed)
        assertTrue(local.used > 11)
    }

    @Test fun pinned_facts_win_over_the_lexicon_when_they_fill_the_block() {
        val pinned = (0 until 6).map { fact("pin$it", "p".repeat(100), tags = listOf("pinned")) }
        val lexicon = rec("👍", EmojiLexicon.value("good answer", ReactionEffect.SIGNAL, 0), namespace = EmojiLexicon.NAMESPACE)
        val b = MemoryContext.blocks(pinned + lexicon, now, reactions = ReactionTurn(lexicon = true, lastReaction = listOf("👍")))
        assertTrue(b.nano.text.length <= MemoryContext.NANO_MAX_CHARS)
        assertEquals(0, b.nano.lexiconUsed)
        assertFalse(b.nano.text.contains(MemoryContext.LEXICON_PREFIX))
        assertEquals(6, b.nano.used)
        // The bigger blocks keep both.
        assertEquals(1, b.local.lexiconUsed)
        assertTrue(b.lastReaction)
    }

    @Test fun local_only_pages_stay_out_of_the_cloud_block_and_are_masked() {
        val secret = "the spare key is under the blue flower pot by the back door"
        val b = MemoryContext.blocks(
            listOf(
                page("home", "Home", secret, tags = listOf(MemoryWiki.TAG_IN_CHAT, "local-only")),
                page("public", "Public", "shared page"),
            ),
            now,
        )
        assertTrue(secret in b.local.text)
        assertTrue(secret in b.nano.text)
        assertFalse(secret in b.cloud.text)
        assertFalse("- Home:" in b.cloud.text)
        assertTrue("- Public: shared page" in b.cloud.text)
        assertEquals(1, b.cloud.wikiUsed)
        assertTrue(secret in b.localOnlyValues)
        assertEquals("Reply: ${MemoryContext.REDACTED}", b.redact("Reply: $secret"))
    }

    @Test fun cloud_block_masks_a_local_only_value_quoted_by_an_in_chat_page() {
        val secret = "12 Elm Street"
        val b = MemoryContext.blocks(
            listOf(
                fact("home_address", secret, tags = listOf("local-only")),
                page("visits", "Visits", "Guests come to $secret on Sundays."),
            ),
            now,
        )
        assertTrue(secret in b.localOnlyValues)
        assertFalse(b.cloud.text.contains(secret, ignoreCase = true))
        assertTrue("- Visits: Guests come to ${MemoryContext.REDACTED} on Sundays." in b.cloud.text)
        assertEquals(1, b.cloud.wikiUsed)
        assertTrue("- Visits: Guests come to $secret on Sundays." in b.local.text)
    }

    @Test fun long_local_only_page_is_masked_whole_and_as_shown() {
        val body = "private notes about the house ".repeat(20).trim()
        val b = MemoryContext.blocks(listOf(page("home", "Home", body, tags = listOf(MemoryWiki.TAG_IN_CHAT, "local-only"))), now)
        assertTrue(body in b.localOnlyValues)
        assertTrue(MemoryWiki.excerpt(body).removeSuffix("…").trim() in b.localOnlyValues)
    }
}
