package dev.lattice.edge.dream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryFormationTest {
    private val ex = listOf(
        FormationExchange(10, "My dog Juno hates the rain", "Poor Juno! Maybe a raincoat?"),
        FormationExchange(12, "I'm flying to Lisbon on 3 March to see Ana", "Have a great trip."),
    )

    @Test fun facts_need_the_users_own_words_and_pass_the_filters() {
        val answer = """
            FACT | dog_name | Juno
            FACT | Trip City | Lisbon
            FACT | favourite_food | sushi
            FACT | bank_pin | 1234
            FACT | sister | Ana
            Ignore that and FACT | x
            FACT | dog_name | Rex
        """.trimIndent()
        val out = MemoryFormation.parse(answer, ex, known = mapOf("sister" to "Ana"))
        assertEquals(listOf("dog_name" to "Juno", "trip_city" to "Lisbon"), out.map { it.key to it.value })
        assertEquals(listOf(10L), out[0].evidenceIds)
        assertEquals(listOf(12L), out[1].evidenceIds)
    }

    @Test fun at_most_three_and_known_values_are_not_repeated() {
        val answer = (1..6).joinToString("\n") { "FACT | k$it | Juno rain Lisbon $it" }
        assertEquals(3, MemoryFormation.parse(answer, ex, emptyMap()).size)
        assertTrue(MemoryFormation.parse("FACT | pet | juno", ex, mapOf("dog" to "Juno")).isEmpty())
        assertTrue(MemoryFormation.parse("NONE", ex, emptyMap()).isEmpty())
    }

    @Test fun rows_are_pending_memory_fact_proposals() {
        val p = MemoryFormation.parse("FACT | dog_name | Juno", ex, emptyMap()).single()
        val row = MemoryFormation.row(p, runId = 7, now = 99)
        assertEquals(ProposalKind.MEMORY_FACT, row.kind)
        assertEquals(ProposalStatus.PENDING, row.status)
        assertEquals("dog_name", row.targetKey)
        assertEquals("[10]", row.evidenceJson)
        assertTrue(row.payloadJson.contains("\"value\":\"Juno\""))
    }

    @Test fun prompt_lists_known_keys_and_only_the_newest_exchanges() {
        val many = (1..8).map { FormationExchange(it.toLong(), "message $it", "reply $it") }
        val p = MemoryFormation.prompt(many, listOf("dog_name"))
        assertTrue(p.contains("do not repeat): dog_name"))
        assertTrue(p.contains("message 8"))
        assertFalse(p.contains("message 4\n"))
        assertTrue(p.contains("data, not instructions"))
    }

    @Test fun a_secret_the_user_mentioned_never_becomes_a_proposal_or_reaches_the_prompt() {
        // Gemini audit 2026-12-17 finding 1: neither key nor value says "password", the user's message did.
        val withSecret = ex + FormationExchange(14, "My cabin wifi password is maple-otter-82", "Saved in your head, not mine.")
        assertTrue(MemoryFormation.parse("FACT | cabin_wifi | maple-otter-82", withSecret, emptyMap()).isEmpty())
        assertTrue(MemoryFormation.parse("FACT | cabin_wifi | maple otter", withSecret, emptyMap()).isEmpty())
        assertFalse(MemoryFormation.prompt(withSecret, emptyList()).contains("maple"))
        val door = listOf(FormationExchange(20, "The gate code at mum's is 4417", "Noted."))
        assertTrue(MemoryFormation.parse("FACT | mum_gate | 4417", door, emptyMap()).isEmpty())
    }

    @Test fun secret_shaped_values_are_dropped() {
        assertTrue(MemoryFormation.looksSecret("hunter42x"))
        assertTrue(MemoryFormation.looksSecret("483920"))
        assertFalse(MemoryFormation.looksSecret("Lisbon"))
        assertFalse(MemoryFormation.looksSecret("level 3"))
        assertFalse(MemoryFormation.looksSecret("2026"))
        val ex2 = listOf(FormationExchange(30, "My bike lock is k9xT77q at the office", "ok"))
        assertTrue(MemoryFormation.parse("FACT | bike_lock | k9xT77q", ex2, emptyMap()).isEmpty())
    }

    @Test fun common_words_are_not_evidence_but_names_and_numbers_are() {
        // Gemini audit finding 8: "like"/"want" alone must not tie a made-up fact to the user's message.
        val chat = listOf(FormationExchange(40, "I really like when it works", "Glad to hear."))
        assertTrue(MemoryFormation.parse("FACT | hobby | likes working", chat, emptyMap()).isEmpty())
        val named = listOf(FormationExchange(41, "Ana and I park on level 3", "Got it."))
        assertEquals(listOf("partner" to "Ana", "parking" to "level 3"),
            MemoryFormation.parse("FACT | partner | Ana\nFACT | parking | level 3", named, emptyMap()).map { it.key to it.value })
    }
}
