package dev.lattice.edge.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StoredReplyTest {
    @Test fun complete_reply_is_a_normal_row() {
        assertEquals(StoredReply("Paris.", isError = false), StoredReply.of("Paris.", null))
    }

    @Test fun empty_reply_is_an_error_row() {
        assertEquals(StoredReply("[error] boom", isError = true), StoredReply.of("", "boom"))
        assertEquals(StoredReply("[error] no reply", isError = true), StoredReply.of("  ", null))
    }

    /** FallbackPolicy: with fallback off, stay on the first engine and show its error. */
    @Test fun reply_cut_short_by_an_error_keeps_text_and_shows_the_error() {
        val s = StoredReply.of("The capital of France is ", "Gemini Nano failed: model crashed")
        assertTrue(s.isError)
        assertEquals("The capital of France is\n\n[error] Gemini Nano failed: model crashed", s.content)
    }

    @Test fun reply_the_user_stopped_stays_a_normal_row() {
        val s = StoredReply.of("The capital of", "Cancelled", cancelled = true)
        assertFalse(s.isError)
        assertEquals("The capital of", s.content)
    }

    /** The bug lived in ChatRepository's save step, so pin that it stores through StoredReply. */
    @Test fun chat_repository_saves_replies_through_stored_reply() {
        var d = File("").absoluteFile
        while (!File(d, "app").isDirectory && d.parentFile != null) d = d.parentFile
        val f = File(d, "app/src/main/kotlin/dev/lattice/edge/chat/ChatRepository.kt")
        assertTrue("missing: $f", f.isFile)
        val src = f.readText()
        assertTrue("ChatRepository must build the row with StoredReply.of", "StoredReply.of(reply.text, error, cancelled)" in src)
        assertTrue("isError must come from StoredReply", "isError = stored.isError" in src)
        assertTrue("content must come from StoredReply", "content = stored.content" in src)
    }
}
