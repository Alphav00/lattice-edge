package dev.lattice.edge.vision

import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.engine.ConversationReuse
import dev.lattice.edge.model.Attachment
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageInputTest {
    private fun img(vararg ids: String) = ids.map { Attachment(it) }
    private val older = ChatMsg(Role.USER, "look", attachments = img("a"))
    private val reply = ChatMsg(Role.ASSISTANT, "a cat")
    private val newest = ChatMsg(Role.USER, "and this", attachments = img("b"))
    private val history = listOf(ChatMsg(Role.SYSTEM, "sys"), older, reply, newest)

    @Test fun older_images_replay_as_omitted_and_the_newest_keeps_its_image() {
        val r = ImageInput.replay(history)
        assertEquals("look\n[image omitted]", r[1].content)
        assertTrue(r[1].attachments.isEmpty())
        assertEquals(newest, r[3])
    }

    @Test fun image_only_older_message_becomes_just_the_marker() {
        val r = ImageInput.replay(listOf(ChatMsg(Role.USER, "", attachments = img("a")), reply, ChatMsg(Role.USER, "next")))
        assertEquals(ImageInput.OMITTED, r[0].content)
    }

    @Test fun history_without_older_images_is_returned_as_is() {
        val h = listOf(reply, newest)
        assertTrue(ImageInput.replay(h) === h)
    }

    @Test fun image_turn_detection_uses_the_newest_user_message() {
        assertTrue(ImageInput.isImageTurn(history))
        assertFalse(ImageInput.isImageTurn(history + ChatMsg(Role.USER, "text only")))
    }

    @Test fun no_vision_blocks_with_a_text_only_option() {
        val g = ImageInput.gate(history, VisionSupport.NoVision("no vision encoder"))
        g as ImageGate.Blocked
        assertTrue(g.notice.contains("no vision encoder"))
        assertTrue(g.textOnly.last().attachments.isEmpty())
        assertEquals("and this", g.textOnly.last().content)
        assertEquals(ImageGate.Allowed, ImageInput.gate(history, VisionSupport.Supported))
        assertEquals(ImageGate.Allowed, ImageInput.gate(history, VisionSupport.Unknown))
        assertEquals(ImageGate.Allowed, ImageInput.gate(listOf(reply, ChatMsg(Role.USER, "hi")), VisionSupport.NoVision("x")))
    }

    @Test fun budget_counts_each_image_as_a_fixed_cost() {
        val plain = ContextBudget.estimate(ChatMsg(Role.USER, "hi"))
        val two = ContextBudget.estimate(ChatMsg(Role.USER, "hi", attachments = img("a", "b")))
        assertEquals(plain + 2 * ContextBudget.IMAGE_TOKENS, two)
    }

    @Test fun fit_counts_images_and_never_cuts_them() {
        val window = ContextBudget.Window(totalTokens = 4096, reserveOutput = 1024)
        val last = ChatMsg(Role.USER, "q " + "x".repeat(20000), attachments = img("a"))
        val fit = ContextBudget.fit(listOf(ChatMsg(Role.SYSTEM, "sys"), last), window)
        assertEquals(img("a"), fit.history.last().attachments)
        assertTrue(fit.estTokens <= window.inputBudget)
    }

    @Test fun fingerprint_includes_attachment_ids() {
        val a = ChatMsg(Role.USER, "same", attachments = img("a"))
        val b = ChatMsg(Role.USER, "same", attachments = img("b"))
        assertTrue(ConversationReuse.fingerprint(a) != ConversationReuse.fingerprint(b))
        assertEquals(ConversationReuse.fingerprint(ChatMsg(Role.USER, "same")), ConversationReuse.fingerprint(ChatMsg(Role.USER, "same")))
        assertTrue(ConversationReuse.fingerprint(a) != ConversationReuse.fingerprint(ChatMsg(Role.USER, "same")))
    }

    @Test fun reuse_never_continues_across_an_image_turn() {
        val key = ConversationReuse.Key("c", "/m", "GPU", "sys", emptyList(), "o")
        val u1 = ChatMsg(Role.USER, "hi")
        val a1 = ChatMsg(Role.ASSISTANT, "hello")
        val u2 = ChatMsg(Role.USER, "see", attachments = img("a"))
        val seen = listOf(u1, a1).map(ConversationReuse::fingerprint)
        val d = ConversationReuse.decide(key, seen, 50, key, listOf(u1, a1, u2), false, true, 2800)
        assertEquals(ConversationReuse.Decision.Rebuild("image turn"), d)
        assertFalse(ConversationReuse.keepAfterTurn(true, true, false, true, "ok", 10, 1024, hadImages = true))
        assertTrue(ConversationReuse.keepAfterTurn(true, true, false, true, "ok", 10, 1024))
    }
}
