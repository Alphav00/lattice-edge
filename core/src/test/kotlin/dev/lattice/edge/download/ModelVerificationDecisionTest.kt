package dev.lattice.edge.download

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

class ModelVerificationDecisionTest {
    private val payload = "LITERTLM-fake-weights-payload-for-decision-tests".toByteArray(Charsets.UTF_8)
    private val sha = ModelArtifactVerifier.sha256Hex(payload)
    private val url = "https://example.test/models/m.litertlm"
    private val entry = ModelAllowlistEntry(
        name = "m.litertlm",
        url = url,
        sha256 = sha,
        size = payload.size.toLong(),
        kind = ModelArtifactKind.LLM,
    )
    private val pinnedList = AllowlistLoad.Loaded(ModelAllowlist(models = listOf(entry)))
    private val emptyList = AllowlistLoad.Loaded(ModelAllowlist())
    private val header = payload.copyOfRange(0, 16)

    @Test
    fun downloadPinnedMatchIsAcceptPinned() {
        val d = ModelVerificationDecision.forDownload(pinnedList, url, "m.litertlm", payload.size.toLong(), sha, header)
        assertEquals(ModelVerificationDecision.Decision.AcceptPinned(sha), d)
    }

    @Test
    fun downloadPinnedMatchByNameIsAcceptPinned() {
        val d = ModelVerificationDecision.forDownload(pinnedList, "https://mirror.test/m.litertlm", "m.litertlm", payload.size.toLong(), sha, header)
        assertTrue(d is ModelVerificationDecision.Decision.AcceptPinned)
    }

    @Test
    fun downloadPinnedWrongHashIsRejected() {
        val other = ModelArtifactVerifier.sha256Hex("x".toByteArray())
        val d = ModelVerificationDecision.forDownload(pinnedList, url, "m.litertlm", payload.size.toLong(), other, header)
        assertTrue(d is ModelVerificationDecision.Decision.Reject)
        assertEquals(ModelArtifactVerifier.MISMATCH_MESSAGE, (d as ModelVerificationDecision.Decision.Reject).userMessage)
    }

    @Test
    fun downloadPinnedWrongSizeIsRejected() {
        val d = ModelVerificationDecision.forDownload(pinnedList, url, "m.litertlm", payload.size + 1L, sha, header)
        assertTrue(d is ModelVerificationDecision.Decision.Reject)
    }

    @Test
    fun downloadWithoutPinIsAcceptUnpinned() {
        val d = ModelVerificationDecision.forDownload(emptyList, url, "m.litertlm", payload.size.toLong(), sha, header)
        assertEquals(ModelVerificationDecision.Decision.AcceptUnpinned(sha), d)
    }

    @Test
    fun downloadHtmlIsRejectedEvenWithoutPin() {
        val html = "<!DOCTYPE html><html>".toByteArray()
        val d = ModelVerificationDecision.forDownload(emptyList, url, "m.litertlm", 20, sha, html)
        assertTrue(d is ModelVerificationDecision.Decision.Reject)
    }

    @Test
    fun downloadFailsClosedWhenAllowlistUnavailable() {
        val load = AllowlistLoad.from { throw IOException("asset missing") }
        assertTrue(load is AllowlistLoad.Unavailable)
        val d = ModelVerificationDecision.forDownload(load, url, "m.litertlm", payload.size.toLong(), sha, header)
        assertTrue(d is ModelVerificationDecision.Decision.Reject)
        assertEquals(AllowlistLoad.UNAVAILABLE_MESSAGE, (d as ModelVerificationDecision.Decision.Reject).userMessage)
    }

    @Test
    fun malformedAllowlistIsUnavailableNotEmpty() {
        val load = AllowlistLoad.from { "{ not json" }
        assertTrue(load is AllowlistLoad.Unavailable)
    }

    @Test
    fun validAllowlistLoads() {
        val load = AllowlistLoad.from { ModelAllowlist.encode(ModelAllowlist(models = listOf(entry))) }
        assertEquals(pinnedList, load)
    }

    @Test
    fun importDecisions() {
        assertTrue(ModelVerificationDecision.forImport(pinnedList, payload.size.toLong(), sha, header) is ModelVerificationDecision.Decision.AcceptPinned)
        assertTrue(ModelVerificationDecision.forImport(emptyList, payload.size.toLong(), sha, header) is ModelVerificationDecision.Decision.AcceptUnpinned)
        assertTrue(ModelVerificationDecision.forImport(pinnedList, payload.size + 5L, sha, header) is ModelVerificationDecision.Decision.Reject)
        val unavailable = AllowlistLoad.Unavailable("bad")
        assertTrue(ModelVerificationDecision.forImport(unavailable, payload.size.toLong(), sha, header) is ModelVerificationDecision.Decision.Reject)
    }

    @Test
    fun labelsSayVerifiedOnlyWhenPinned() {
        assertEquals("Verified (sha256: ${sha.take(12)})", ModelVerificationDecision.label(true, sha))
        assertEquals("Downloaded (not pinned) (sha256: ${sha.take(12)})", ModelVerificationDecision.label(false, sha))
        assertEquals("Downloaded (not pinned)", ModelVerificationDecision.label(false, null))
        assertTrue(!ModelVerificationDecision.label(false, sha).startsWith("Verified"))
    }

    @Test
    fun resumedHashSeedsPriorBytes() {
        val split = 7
        val h = StreamingArtifactHasher()
        h.seed(ByteArrayInputStream(payload.copyOfRange(0, split)))
        val rest = payload.copyOfRange(split, payload.size)
        h.update(rest, 0, rest.size)
        assertEquals(sha, h.sha256Hex())
        assertEquals(payload.size.toLong(), h.bytes)
        assertArrayEquals(payload, h.headerSample)
    }

    @Test
    fun headerSampleIsCapped() {
        val big = ByteArray(1000) { 'a'.code.toByte() }
        val h = StreamingArtifactHasher(sampleLimit = 256)
        h.update(big, 0, big.size)
        assertEquals(256, h.headerSample.size)
    }

    private val failingStream = object : InputStream() {
        private var calls = 0
        override fun read(): Int = throw IOException("disk error")
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (calls++ == 0) { b[off] = 1; return 1 }
            throw IOException("disk error")
        }
    }

    @Test
    fun ioErrorDuringHashPropagates() {
        try {
            ModelArtifactVerifier.sha256Hex(failingStream)
            fail("expected IOException")
        } catch (e: IOException) {
            assertEquals("disk error", e.message)
        }
    }

    @Test
    fun ioErrorDuringResumeSeedPropagates() {
        val stream = object : InputStream() {
            override fun read(): Int = throw IOException("seed error")
            override fun read(b: ByteArray, off: Int, len: Int): Int = throw IOException("seed error")
        }
        try {
            StreamingArtifactHasher().seed(stream)
            fail("expected IOException")
        } catch (e: IOException) {
            assertEquals("seed error", e.message)
        }
    }
}
