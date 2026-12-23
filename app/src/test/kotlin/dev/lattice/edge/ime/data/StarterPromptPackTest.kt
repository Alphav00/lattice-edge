package dev.lattice.edge.ime.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StarterPromptPackTest {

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
}
