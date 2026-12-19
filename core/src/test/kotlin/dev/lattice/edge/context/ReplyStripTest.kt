package dev.lattice.edge.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyStripTest {
    private fun env(vararg m: ThreadMessage) = ContextEnvelope("com.chat", "k1", m.toList(), "", OperatingMode.CHIEF_OF_STAFF)
    private val them = ThreadMessage("Ann", "dinner at 7?", 2_000L, false)
    private val me = ThreadMessage("SELF", "sure", 3_000L, true)

    @Test fun suggests_after_their_message_not_after_mine() {
        assertTrue(ReplyStrip.shouldSuggest("com.chat", emptySet(), env(them)))
        assertFalse(ReplyStrip.shouldSuggest("com.chat", emptySet(), env(them, me)))
        assertFalse(ReplyStrip.shouldSuggest("com.chat", emptySet(), env()))
    }

    @Test fun never_ai_app_gets_nothing() {
        assertFalse(ReplyStrip.shouldSuggest("com.chat", setOf("com.chat"), env(them)))
        assertTrue(ReplyStrip.shouldSuggest("com.chat", setOf("com.bank"), env(them)))
    }

    @Test fun stamp_changes_only_with_a_new_message() {
        val a = ReplyStrip.stamp(env(them))
        assertEquals(a, ReplyStrip.stamp(env(them)))
        assertNotEquals(a, ReplyStrip.stamp(env(them, ThreadMessage("Ann", "or 8", 4_000L, false))))
        assertNull(ReplyStrip.stamp(env()))
    }

    @Test fun one_pill_per_known_action_none_for_the_rest() {
        assertEquals("Add to calendar", ReplyStrip.actionLabel("CREATE_CALENDAR"))
        assertEquals("Send to swarm", ReplyStrip.actionLabel("DISPATCH_SWARM"))
        assertNull(ReplyStrip.actionLabel("NONE"))
        assertNull(ReplyStrip.actionLabel("rm -rf"))
    }
}
