package dev.lattice.edge.ui

import dev.lattice.edge.decision.DecisionModels
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LiteRtEmbeddingShadowEmbedderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun fakeBundleFile(): File = tmp.newFile(DecisionModels.FILE_NAME).apply {
        writeText("stub-bundle")
    }

    private fun unitVector(seed: Int, dim: Int = PhiShadowContract.DIM): FloatArray {
        val raw = FloatArray(dim) { i -> ((i + seed) % 7 + 1).toFloat() }
        val norm = kotlin.math.sqrt(raw.sumOf { (it * it).toDouble() }).toFloat()
        return FloatArray(dim) { raw[it] / norm }
    }

    @Test
    fun produces_contract_score_with_signature_and_no_double_prefix() = runTest {
        val bundle = fakeBundleFile()
        val seenInputs = mutableListOf<String>()
        val embedder = LiteRtEmbeddingShadowEmbedder(
            modelFile = { bundle },
            openBackend = { _, _ ->
                object : LiteRtEmbeddingBackend {
                    override fun embed(text: String, outputSize: Int): FloatArray {
                        assertEquals(PhiShadowContract.DIM, outputSize)
                        seenInputs += text
                        return unitVector(if (text.contains("note")) 1 else 2)
                    }

                    override fun close() = Unit
                }
            },
        )
        try {
            val sig = embedder.signature()
            assertEquals("litertlm-0.21.0:${DecisionModels.FILE_NAME}@${PhiShadowContract.DIM}", sig)
            val scorer = ShadowScorer(embedder, StandardTestDispatcher(testScheduler))
            val score = scorer.score("A2", "Spec", "Ship note", 1L) { 1L }
            assertNotNull(score)
            assertEquals(ShadowStatus.OK, score?.status)
            assertNotNull(score?.cosine)
            assertTrue(score!!.cosine!! in -1f..1f)
            assertEquals(2, seenInputs.size)
            for (input in seenInputs) {
                assertTrue(input.startsWith(PhiShadowContract.PREFIX))
                assertTrue(
                    "prefix must not be doubled: $input",
                    !input.removePrefix(PhiShadowContract.PREFIX).startsWith(PhiShadowContract.PREFIX),
                )
            }
        } finally {
            embedder.close()
        }
    }

    @Test
    fun normalizes_prefix_for_direct_embed_call_without_double_prefixing() {
        val bare = LiteRtEmbeddingShadowEmbedder.normalizePrefixedInput("  hello world  ")
        assertEquals("${PhiShadowContract.PREFIX}hello world", bare)
        val already = LiteRtEmbeddingShadowEmbedder.normalizePrefixedInput(bare)
        assertEquals(bare, already)
    }

    @Test
    fun missing_bundle_falls_back_to_unavailable() = runTest {
        var opened = false
        val embedder = LiteRtEmbeddingShadowEmbedder(
            modelFile = { null },
            openBackend = { _, _ ->
                opened = true
                error("must not open backend when bundle is missing")
            },
        )
        assertNull(embedder.signature())
        assertNull(embedder.embed("tile text"))
        val score = ShadowScorer(embedder, StandardTestDispatcher(testScheduler))
            .score("A2", "tile", "draft", 1L) { 1L }
        assertEquals(ShadowStatus.UNAVAILABLE, score?.status)
        assertNull(score?.cosine)
        assertTrue(!opened)
    }

    @Test
    fun unavailable_shadow_embedder_fallback_stays_unavailable() = runTest {
        val score = ShadowScorer(UnavailableShadowEmbedder, StandardTestDispatcher(testScheduler))
            .score("A2", "tile", "draft", 1L) { 1L }
        assertEquals(ShadowStatus.UNAVAILABLE, score?.status)
        assertNull(score?.cosine)
    }

    @Test
    fun load_failure_falls_back_to_unavailable_and_remembers_failure() = runTest {
        val bundle = fakeBundleFile()
        val attempts = AtomicInteger(0)
        val embedder = LiteRtEmbeddingShadowEmbedder(
            modelFile = { bundle },
            openBackend = { _, _ ->
                attempts.incrementAndGet()
                throw IllegalStateException("native init failed")
            },
        )
        val first = ShadowScorer(embedder, StandardTestDispatcher(testScheduler))
            .score("A2", "tile", "draft", 1L) { 1L }
        assertEquals(ShadowStatus.UNAVAILABLE, first?.status)
        assertNull(first?.cosine)
        assertEquals(1, attempts.get())
        // Subsequent calls stay on fallback without hammering native init again.
        assertNull(embedder.signature())
        assertNull(embedder.embed("tile"))
        assertEquals(1, attempts.get())
    }

    @Test
    fun wrong_dimension_or_non_finite_vectors_are_refused() = runTest {
        val bundle = fakeBundleFile()
        val wrongDim = LiteRtEmbeddingShadowEmbedder(
            modelFile = { bundle },
            openBackend = { _, _ ->
                object : LiteRtEmbeddingBackend {
                    override fun embed(text: String, outputSize: Int): FloatArray =
                        FloatArray(PhiShadowContract.DIM / 2) { 1f }

                    override fun close() = Unit
                }
            },
        )
        assertNull(wrongDim.embed("tile"))
        val wrongDimScore = ShadowScorer(wrongDim, StandardTestDispatcher(testScheduler))
            .score("A2", "tile", "draft", 1L) { 1L }
        assertEquals(ShadowStatus.UNAVAILABLE, wrongDimScore?.status)
        wrongDim.close()

        val nanVec = FloatArray(PhiShadowContract.DIM) { Float.NaN }
        assertNull(LiteRtEmbeddingShadowEmbedder.validateVector(nanVec))
        val unnormalized = FloatArray(PhiShadowContract.DIM) { 1f }
        assertNull(LiteRtEmbeddingShadowEmbedder.validateVector(unnormalized))
    }

    @Test
    fun close_releases_backend_once_and_prevents_reopen() = runTest {
        val bundle = fakeBundleFile()
        val opens = AtomicInteger(0)
        val closes = AtomicInteger(0)
        val embedder = LiteRtEmbeddingShadowEmbedder(
            modelFile = { bundle },
            openBackend = { _, _ ->
                opens.incrementAndGet()
                object : LiteRtEmbeddingBackend {
                    override fun embed(text: String, outputSize: Int): FloatArray = unitVector(3)
                    override fun close() {
                        closes.incrementAndGet()
                    }
                }
            },
        )
        assertNotNull(embedder.embed("hello"))
        assertEquals(1, opens.get())
        assertEquals(0, closes.get())
        embedder.close()
        embedder.close()
        assertEquals(1, closes.get())
        assertNull(embedder.signature())
        assertNull(embedder.embed("after close"))
        assertEquals(1, opens.get())
    }
}
