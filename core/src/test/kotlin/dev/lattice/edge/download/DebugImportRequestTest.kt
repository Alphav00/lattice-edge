package dev.lattice.edge.download

import dev.lattice.edge.download.DebugImportRequest.Card
import dev.lattice.edge.download.DebugImportRequest.Parsed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugImportRequestTest {
    @Test fun a_plain_name_goes_to_the_chat_card_by_default() {
        assertEquals(Parsed.Ok("gemma-4-E2B-it.litertlm", Card.CHAT), DebugImportRequest.parse("gemma-4-E2B-it.litertlm", null))
    }

    @Test fun the_card_can_be_named() {
        assertEquals(Card.DECISION, (DebugImportRequest.parse("embeddinggemma-2-740m.litertlm", "Decision") as Parsed.Ok).card)
        assertEquals(Card.GGUF, (DebugImportRequest.parse("qwen.gguf", "gguf") as Parsed.Ok).card)
    }

    @Test fun paths_parent_steps_and_hidden_files_are_refused() {
        for (bad in listOf("../x.gguf", "a/b.gguf", "a\\\\b.gguf", "..", ".hidden", "x..gguf", "", "  ", null, "a\nb")) {
            assertTrue("should refuse $bad", DebugImportRequest.parse(bad, null) is Parsed.Bad)
        }
    }

    @Test fun an_unknown_card_is_refused() {
        assertTrue(DebugImportRequest.parse("x.gguf", "voice") is Parsed.Bad)
    }
}
