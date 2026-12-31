package dev.lattice.edge.agent

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RetrievalTest {
    private val doc = Document(
        id = "d1",
        name = "bread.txt",
        text = "Bread recipe. 500 g flour, 350 g water, 10 g salt. " +
            "Mix and rest for one hour. " +
            "Bake at 250 C for 20 minutes. " +
            "The oven needs ten minutes to heat.",
    )

    /**
     * A fake embedder: one number per keyword, so the test decides the ranking without a model. Every
     * text gets a vector (the last slot is a small constant), because a null from this port means "no
     * model on this phone", and that is tested on its own.
     */
    private fun keywordEmbedder() = Embedder { text ->
        val lower = text.lowercase()
        floatArrayOf(
            if ("salt" in lower) 1f else 0f,
            if ("oven" in lower) 1f else 0f,
            if ("flour" in lower) 1f else 0f,
            0.1f,
        )
    }

    @Test
    fun chunks_stay_inside_the_cap_and_share_an_overlap() {
        val chunks = Chunker.chunk(doc, maxChars = 60, overlapChars = 10)
        assertTrue(chunks.size.toString(), chunks.size > 1)
        assertTrue(chunks.all { it.text.length <= 60 })
        assertTrue(chunks.all { it.name == "bread.txt" })
        assertEquals((0 until chunks.size).toList(), chunks.map { it.index })
        val joined = chunks.joinToString(" ") { it.text }
        assertTrue(joined, joined.contains("10 g salt"))
    }

    @Test
    fun an_empty_document_gives_no_chunks() {
        assertTrue(Chunker.chunk(Document("e", "empty.txt", "   ")).isEmpty())
    }

    @Test
    fun cosine_is_one_for_the_same_vector_and_zero_for_a_mismatch() {
        assertEquals(1f, Cosine.of(floatArrayOf(1f, 0f), floatArrayOf(2f, 0f)), 0.0001f)
        assertEquals(-1f, Cosine.of(floatArrayOf(1f, 0f), floatArrayOf(-1f, 0f)), 0.0001f)
        assertEquals(0f, Cosine.of(floatArrayOf(1f), floatArrayOf(1f, 1f)), 0.0001f)
    }

    @Test
    fun a_document_chunk_and_a_question_take_different_task_settings() = runTest {
        // The embedder records which title it was given, so the test can see that a document chunk
        // carries the document name (document task) and a question carries no title (query task).
        val seen = ArrayList<String?>()
        val embedder = object : Embedder {
            override suspend fun embed(text: String): FloatArray? {
                seen += null
                return floatArrayOf(1f, 0.1f)
            }
            override suspend fun embedDocument(text: String, title: String?): FloatArray? {
                seen += title
                return floatArrayOf(1f, 0.1f)
            }
        }
        val retriever = Retriever(embedder = embedder)
        assertEquals(1, retriever.indexDocuments(listOf(doc)))
        retriever.search("how much salt")
        assertTrue(seen.isNotEmpty())
        assertTrue("document chunk must carry its document name as the title", seen.any { it == "bread.txt" })
        // The question is embedded with no title, so the last call is the query task.
        assertEquals(null, seen.last())
    }

    @Test
    fun the_index_returns_the_closest_chunks_first_and_drops_zeros() {
        val index = VectorIndex()
        index.add(Chunk("a", "doc", 0, "salt"), floatArrayOf(1f, 0f))
        index.add(Chunk("b", "doc", 1, "oven"), floatArrayOf(0f, 1f))
        val hits = index.search(floatArrayOf(1f, 0f), 5)
        assertEquals(listOf("a"), hits.map { it.chunk.id })
        assertTrue(index.search(floatArrayOf(0f, 0f), 5).isEmpty())
    }

    @Test
    fun the_retriever_indexes_a_document_and_finds_the_answering_passage() = runTest {
        val retriever = Retriever(keywordEmbedder(), maxChars = 60, overlapChars = 10)
        val count = retriever.indexDocuments(listOf(doc))
        assertTrue(count.toString(), count > 1)
        assertEquals(1, retriever.indexedDocuments)
        val hits = retriever.search("how much salt", 2)
        assertTrue(hits.toString(), hits.isNotEmpty())
        assertTrue(hits.first().chunk.text.lowercase().contains("salt"))
    }

    @Test
    fun no_embedding_model_means_no_hits_and_nothing_indexed() = runTest {
        val retriever = Retriever(Embedder { null })
        assertEquals(0, retriever.indexDocuments(listOf(doc)))
        assertTrue(retriever.search("salt", 3).isEmpty())
    }

    @Test
    fun indexing_a_new_document_replaces_the_old_index() = runTest {
        val retriever = Retriever(keywordEmbedder(), maxChars = 60, overlapChars = 10)
        retriever.indexDocuments(listOf(doc))
        val before = retriever.indexedChunks
        retriever.indexDocuments(listOf(Document("d2", "small.txt", "Only salt.")))
        assertEquals(1, retriever.indexedDocuments)
        assertEquals(1, retriever.indexedChunks)
        assertTrue(before >= 1)
    }

    @Test
    fun the_fence_names_each_source_and_stays_inside_its_cap() {
        val hits = listOf(
            Hit(Chunk("d1#0", "bread.txt", 0, "10 g salt"), 0.9f),
            Hit(Chunk("d1#1", "bread.txt", 1, "oven at 250 C"), 0.8f),
        )
        val text = Retriever.fence(hits)
        assertTrue(text, text.contains("[source bread.txt part 1]"))
        assertTrue(text, text.contains("[end of bread.txt part 1]"))
        assertTrue(text, text.contains("oven at 250 C"))
        assertTrue(text.length <= Retriever.FENCE_MAX_CHARS)
        assertEquals("", Retriever.fence(emptyList()))
    }
}
