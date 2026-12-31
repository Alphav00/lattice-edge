package dev.lattice.edge.agent

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The PDF reader is proved against two real files that live beside this test: `sample.pdf` holds two
 * lines of text in a Flate-compressed content stream, and `scan.pdf` holds only drawn shapes, the
 * shape of a scanned page with no text layer. Both were made once and are read from the classpath.
 */
class PdfTextTest {
    private fun fixture(name: String): ByteArray {
        val stream = javaClass.classLoader.getResourceAsStream("agent/$name")
            ?: error("missing test fixture agent/$name")
        return stream.use { it.readBytes() }
    }

    private fun textOf(name: String): PdfTextResult.Text {
        val result = PdfText.extract(fixture(name))
        assertTrue("expected text in $name but got $result", result is PdfTextResult.Text)
        return result as PdfTextResult.Text
    }

    @Test
    fun reads_the_known_words_of_a_small_pdf() {
        val read = textOf("sample.pdf")
        assertTrue(read.text, read.text.contains("Bread needs 10 g salt for 500 g flour."))
        assertTrue(read.text, read.text.contains("The oven heats for ten minutes."))
        assertEquals(read.text, 2, read.text.lines().count { it.isNotBlank() })
        assertEquals(1, read.streams)
    }

    @Test
    fun a_pdf_with_no_text_layer_says_there_is_no_text() {
        val result = PdfText.extract(fixture("scan.pdf"))
        assertTrue("expected no text but got $result", result is PdfTextResult.NoText)
        assertEquals(PdfText.NO_TEXT, (result as PdfTextResult.NoText).reason)
        assertFalse(result.reason.isBlank())
    }

    @Test
    fun a_file_that_is_not_a_pdf_is_refused_and_never_returns_a_string() {
        val result = PdfText.extract("Bread recipe, 10 g salt.".toByteArray())
        assertTrue(result is PdfTextResult.NoText)
        assertEquals("not a PDF file", (result as PdfTextResult.NoText).reason)
        assertTrue(PdfText.extract(ByteArray(0)) is PdfTextResult.NoText)
    }

    @Test
    fun an_escaped_bracket_and_a_hex_string_are_read_as_text() {
        // A hand-built stream: one literal string with an escaped bracket, one hex string with the
        // word "salt", shown with TJ so the kerning gap keeps them apart.
        val content = "BT /F1 12 Tf 72 720 Td [(Bread needs 10 g) -300 (salt)] TJ " +
            "<666C6F7572> Tj ET"
        val stream = content.toByteArray(Charsets.ISO_8859_1)
        val pdf = buildString {
            append("%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
            append("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")
            append("3 0 obj\n<< /Type /Page /Contents 4 0 R >>\nendobj\n")
            append("4 0 obj\n<< /Length ${stream.size} >>\nstream\n")
            append(String(stream, Charsets.ISO_8859_1))
            append("\nendstream\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n")
        }
        val result = PdfText.extract(pdf.toByteArray(Charsets.ISO_8859_1))
        assertTrue("$result", result is PdfTextResult.Text)
        val text = (result as PdfTextResult.Text).text
        assertTrue(text, text.contains("Bread needs 10 g salt"))
        assertTrue(text, text.contains("flour"))
    }

    @Test
    fun a_pdf_over_the_page_cap_stops_at_the_cap_and_says_so() {
        val pdf = buildString {
            append("%PDF-1.4\n")
            repeat(PdfText.MAX_PAGES + 1) { i ->
                append("stream\nBT (page $i) Tj\nendstream\n")
            }
        }
        val result = PdfText.extract(pdf.toByteArray(Charsets.ISO_8859_1))
        assertTrue("$result", result is PdfTextResult.Text)
        val text = (result as PdfTextResult.Text).text
        assertTrue(text, text.contains("truncated"))
        assertEquals(PdfText.MAX_PAGES, result.streams)
    }

    @Test
    fun the_pdf_text_reaches_retrieval_and_memory() = runTest {
        val read = textOf("sample.pdf")
        val document = Document(id = "pdf:1", name = "sample.pdf", text = read.text)

        // Retrieval: the text becomes chunks and the salt passage comes back for the salt question.
        val chunks = Chunker.chunk(document)
        assertEquals(1, chunks.size)
        val retriever = Retriever(embedder = Embedder { text ->
            val lower = text.lowercase()
            floatArrayOf(
                if ("salt" in lower) 1f else 0f,
                if ("oven" in lower) 1f else 0f,
                0.1f,
            )
        })
        assertEquals(1, retriever.indexDocuments(listOf(document)))
        val hits = retriever.search("how much salt")
        assertEquals(1, hits.size)
        assertEquals("sample.pdf", hits.first().chunk.name)
        assertTrue(hits.first().chunk.text, hits.first().chunk.text.contains("10 g salt"))

        // Memory: the text carried in the oldest turn is the summary line of the seventh turn on.
        val history = ArrayList<ChatMsg>()
        history += ChatMsg(Role.USER, "Summarise sample.pdf. " + read.text)
        history += ChatMsg(Role.ASSISTANT, "500 g flour takes 10 g salt.")
        for (turn in 1..7) {
            history += ChatMsg(Role.USER, "question $turn")
            history += ChatMsg(Role.ASSISTANT, "answer $turn")
        }
        val window = ConversationMemory.window(history, ConversationPolicy(maxExchanges = 6))
        // Eight exchanges with six kept leaves the first two, four messages, in the summary.
        assertEquals(4, window.dropped)
        assertTrue(window.summary, window.summary.contains("10 g salt for 500 g flour"))
        assertTrue(window.kept.none { it.content.contains("The oven heats") })
    }
}
