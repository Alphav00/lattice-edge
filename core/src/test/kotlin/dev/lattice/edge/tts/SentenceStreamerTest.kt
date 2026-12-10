package dev.lattice.edge.tts

import dev.lattice.edge.tts.SentenceStreamer.Update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceStreamerTest {
    /** Feeds [text] in steps of [step] characters, then finishes; returns every emitted sentence. */
    private fun stream(text: String, step: Int = 3, minChars: Int = 1): List<String> {
        val s = SentenceStreamer(minChars)
        val out = ArrayList<String>()
        var i = 0
        while (i < text.length) {
            i = minOf(text.length, i + step)
            val u = s.update(text.substring(0, i))
            assertTrue("no restart while the text only grows", u !is Update.Restart)
            if (u is Update.Emit) out += u.sentences
        }
        out += s.finish(text)
        return out
    }

    private fun emitted(u: Update): List<String> = (u as? Update.Emit)?.sentences ?: emptyList()

    @Test fun a_sentence_is_emitted_once_the_next_one_starts() {
        val s = SentenceStreamer(minChars = 1)
        assertEquals(Update.None, s.update("Hel"))
        assertEquals(listOf("Hello."), emitted(s.update("Hello. Wo")))
        assertEquals(Update.None, s.update("Hello. World."))
        assertEquals(listOf("World."), s.finish("Hello. World."))
    }

    @Test fun decimals_are_not_split() {
        val s = SentenceStreamer(minChars = 1)
        assertEquals(Update.None, s.update("It costs 3."))
        assertEquals(Update.None, s.update("It costs 3.5 euros"))
        assertEquals(listOf("It costs 3.5 euros."), s.finish("It costs 3.5 euros."))
    }

    @Test fun an_open_code_fence_holds_and_code_is_never_read() {
        val s = SentenceStreamer(minChars = 1)
        val head = "Run this first.\n\n```\nprint(\"Hi. There. You.\")\n"
        assertEquals(listOf("Run this first."), emitted(s.update(head)))
        val mid = head + "x = 1\n"
        assertEquals(Update.None, s.update(mid))
        val done = mid + "```\n\nThat is all. Bye now."
        val rest = emitted(s.update(done)) + s.finish(done)
        assertEquals(listOf("That is all.", "Bye now."), rest)
    }

    @Test fun a_tilde_fence_holds_and_only_its_own_marker_closes_it() {
        val s = SentenceStreamer(minChars = 1)
        val head = "Run this first.\n\n~~~\nprint(\"Hi. There. You.\")\n"
        assertEquals(listOf("Run this first."), emitted(s.update(head)))
        // A backtick line inside a tilde fence does not close it.
        val mid = head + "```\nSay. Nothing. Here.\n"
        assertEquals(Update.None, s.update(mid))
        val done = mid + "~~~\n\nThat is all. Bye now."
        val rest = emitted(s.update(done)) + s.finish(done)
        assertEquals(listOf("That is all.", "Bye now."), rest)
    }

    @Test fun open_fence_finds_the_unclosed_line() {
        assertEquals(-1, SentenceStreamer.openFence("a\n```\nx\n```\nb"))
        assertEquals(2, SentenceStreamer.openFence("a\n~~~~\nx\n~~~\n"))
        assertEquals(2, SentenceStreamer.openFence("a\n    ```kotlin\nx"))
    }

    @Test fun unbalanced_bold_and_links_are_held_until_closed() {
        val s = SentenceStreamer(minChars = 1)
        assertEquals(Update.None, s.update("One. **Two. Thr"))
        assertEquals(listOf("One."), emitted(s.update("One. **Two. Three** four. Fi")).take(1))
        val t = SentenceStreamer(minChars = 1)
        assertEquals(Update.None, t.update("See [the docs. More"))
        assertEquals(Update.None, t.update("See [the docs. More](http://x"))
        val final = "See [the docs. More](http://x) now. End."
        val all = emitted(t.update(final)) + t.finish(final)
        assertEquals(listOf("See the docs.", "More now.", "End."), all)
    }

    @Test fun list_items_come_out_item_by_item() {
        val s = SentenceStreamer(minChars = 1)
        assertEquals(listOf("first item."), emitted(s.update("- first item\n- sec")))
        val u = s.update("- first item\n- second item\n- th")
        assertTrue(emitted(u).contains("second item."))
    }

    @Test fun text_that_does_not_extend_the_old_one_is_a_restart() {
        val s = SentenceStreamer(minChars = 1)
        assertEquals(listOf("Engine one says hi."), emitted(s.update("Engine one says hi. And")))
        assertEquals(Update.Restart, s.update("Engine two"))
        assertEquals(Update.None, s.update("Engine two"))
        assertEquals(listOf("Engine two starts."), emitted(s.update("Engine two starts. Over")))
        assertEquals(listOf("Over."), s.finish("Engine two starts. Over."))
    }

    @Test fun short_sentences_join_the_next_one() {
        val s = SentenceStreamer()
        assertEquals(Update.None, s.update("Sure. Here it"))
        assertEquals(listOf("Sure. Here it comes now."), emitted(s.update("Sure. Here it comes now. Ok")))
        assertEquals(listOf("Ok."), s.finish("Sure. Here it comes now. Ok."))
    }

    @Test fun graphemes_survive_delta_boundaries() {
        val text = "Café time 👋🏽. Flags 🇫🇷 wave. Done."
        for (step in 1..4) {
            assertEquals(listOf("Café time 👋🏽.", "Flags 🇫🇷 wave.", "Done."), stream(text, step))
        }
    }

    @Test fun streamed_text_matches_the_finished_reply() {
        val reply = """
            # Plan

            Sure. Here is **the plan** for today, e.g. a walk. It takes 2.5 hours!

            - Pack water
            - Check the [map](https://example.com) twice

            ```kotlin
            val x = 1. Not read.
            ```

            > Quoted advice. Keep it.

            That's all? Yes.
        """.trimIndent()
        val expected = SpeechText.chunks(reply).joinToString(" ")
        for (step in listOf(1, 2, 5, 13)) {
            for (min in listOf(1, SentenceStreamer.MIN_CHARS)) {
                val got = stream(reply, step, min)
                assertEquals("step $step min $min", expected, got.joinToString(" "))
            }
        }
    }
}
