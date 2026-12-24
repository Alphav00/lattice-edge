package dev.lattice.edge.ime.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StarterPromptPackTest {

    private class FakeFlagStore(var seeded: Boolean = false) : StarterPackFlagStore {
        var markCalls: Int = 0
        override fun isSeeded(): Boolean = seeded
        override fun markSeeded() {
            seeded = true
            markCalls++
        }
    }

    @Test
    fun packContainsExactlyTenUniqueActionReadyPrompts() {
        assertEquals(10, STARTER_PROMPT_PACK.size)
        val ids = STARTER_PROMPT_PACK.map { it.id }.toSet()
        assertEquals(10, ids.size)
        for (prompt in STARTER_PROMPT_PACK) {
            assertTrue("id blank", prompt.id.isNotBlank())
            assertTrue("title blank for ${prompt.id}", prompt.title.isNotBlank())
            assertTrue("body blank for ${prompt.id}", prompt.body.isNotBlank())
            assertTrue("tags blank for ${prompt.id}", prompt.tags.isNotBlank())
        }
    }

    @Test
    fun shippedPackStringsExcludeRestrictedLabel() {
        val forbidden = "in" + "vestor"
        assertFalse(STARTER_PACK_NAME.contains(forbidden, ignoreCase = true))
        for (prompt in STARTER_PROMPT_PACK) {
            assertFalse("${prompt.id} id", prompt.id.contains(forbidden, ignoreCase = true))
            assertFalse("${prompt.id} title", prompt.title.contains(forbidden, ignoreCase = true))
            assertFalse("${prompt.id} body", prompt.body.contains(forbidden, ignoreCase = true))
            assertFalse("${prompt.id} tags", prompt.tags.contains(forbidden, ignoreCase = true))
        }
    }

    @Test
    fun starter09RequiresExplicitConfirmationBeforeOpeningUrl() {
        val openPrompt = STARTER_PROMPT_PACK.firstOrNull { it.id == "starter-09-open-url" }
        assertNotNull(openPrompt)
        val body = openPrompt!!.body.lowercase()
        assertTrue("must ask for confirmation", body.contains("confirmation") || body.contains("confirm"))
        assertTrue("must block opening until confirmed", body.contains("do not open"))
    }

    @Test
    fun seederIsIdempotentAndSeedsOnlyOnce() = runTest {
        val rows = linkedMapOf<String, SavedPromptEntity>()
        var upserts = 0
        val flags = FakeFlagStore()

        val first = StarterPromptPackSeeder.seedIfNeeded(
            findById = { rows[it] },
            upsert = {
                upserts++
                rows[it.id] = it
            },
            flags = flags,
            nowMs = 1_700_000_000_000L,
        )
        assertTrue(first)
        assertEquals(10, rows.size)
        assertEquals(10, upserts)
        assertTrue(flags.seeded)
        assertEquals(1, flags.markCalls)

        val second = StarterPromptPackSeeder.seedIfNeeded(
            findById = { rows[it] },
            upsert = {
                upserts++
                rows[it.id] = it
            },
            flags = flags,
            nowMs = 1_700_000_000_001L,
        )
        assertTrue(second)
        assertEquals(10, upserts)
        assertEquals(1, flags.markCalls)
    }

    @Test
    fun seederFailsSoftWhenDaoThrowsAndLeavesFlagUnset() = runTest {
        val flags = FakeFlagStore()
        var logged: Throwable? = null

        val ok = StarterPromptPackSeeder.seedIfNeeded(
            findById = { null },
            upsert = { throw IllegalStateException("db busy") },
            flags = flags,
            nowMs = 1_700_000_000_000L,
            onError = { logged = it },
        )

        assertFalse(ok)
        assertFalse(flags.seeded)
        assertEquals(0, flags.markCalls)
        assertTrue(logged is IllegalStateException)
    }
}
