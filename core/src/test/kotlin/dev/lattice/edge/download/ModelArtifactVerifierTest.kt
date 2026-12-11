package dev.lattice.edge.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.io.ByteArrayInputStream
import org.junit.Test

class ModelArtifactVerifierTest {
    private val samplePayload = "LITERTLM-fake-weights-payload".toByteArray(Charsets.UTF_8)
    private val sampleSha256 = ModelArtifactVerifier.sha256Hex(samplePayload)

    private val entry = ModelAllowlistEntry(
        name = "gemma-4-E2B-it.litertlm",
        url = "https://example.test/models/gemma-4-E2B-it.litertlm",
        sha256 = sampleSha256,
        size = samplePayload.size.toLong(),
        kind = ModelArtifactKind.LLM,
        minDeviceMemoryInGb = 8,
        estimatedPeakMemoryInBytes = 3_000_000_000L,
        llmSupportImage = true,
        llmSupportAudio = false,
        llmSupportThinking = true,
        commitHash = "deadbeef1234",
        defaultConfig = ModelDefaultConfig(topK = 32, topP = 0.9, temperature = 0.7, maxTokens = 1024),
    )

    @Test
    fun verifyAllowlisted_matches_size_and_sha256() {
        val digest = ModelArtifactVerifier.sha256Hex(ByteArrayInputStream(samplePayload))
        assertEquals(sampleSha256, digest)

        val outcome = ModelArtifactVerifier.verifyAllowlisted(
            entry = entry,
            actualSize = samplePayload.size.toLong(),
            actualSha256 = digest,
            headerSample = samplePayload.copyOfRange(0, 12),
        )
        assertTrue(outcome is ModelArtifactVerifier.VerifyOutcome.Verified)
        val verified = outcome as ModelArtifactVerifier.VerifyOutcome.Verified
        assertEquals(sampleSha256, verified.sha256)
        assertEquals(samplePayload.size.toLong(), verified.actualSize)
        assertEquals("gemma-4-E2B-it.litertlm", verified.entry.name)
    }

    @Test
    fun verifyAllowlisted_rejects_wrong_size() {
        val outcome = ModelArtifactVerifier.verifyAllowlisted(
            entry = entry,
            actualSize = samplePayload.size.toLong() + 1,
            actualSha256 = sampleSha256,
        )
        assertTrue(outcome is ModelArtifactVerifier.VerifyOutcome.Failed)
        val failed = outcome as ModelArtifactVerifier.VerifyOutcome.Failed
        assertEquals(ModelArtifactVerifier.MISMATCH_MESSAGE, failed.userMessage)
        assertTrue(failed.reason.contains("Size mismatch"))
    }

    @Test
    fun verifyAllowlisted_rejects_wrong_hash() {
        val tampered = "LITERTLM-fake-weights-PAYLOAD".toByteArray(Charsets.UTF_8)
        val badHash = ModelArtifactVerifier.sha256Hex(tampered)
        val outcome = ModelArtifactVerifier.verifyAllowlisted(
            entry = entry,
            actualSize = tampered.size.toLong(),
            actualSha256 = badHash,
        )
        assertTrue(outcome is ModelArtifactVerifier.VerifyOutcome.Failed)
        val failed = outcome as ModelArtifactVerifier.VerifyOutcome.Failed
        assertEquals(ModelArtifactVerifier.MISMATCH_MESSAGE, failed.userMessage)
        assertEquals(badHash, failed.actualSha256)
        assertTrue(failed.reason.contains("SHA-256 mismatch"))
    }

    @Test
    fun verifyAllowlisted_rejects_entry_without_pinned_size() {
        val outcome = ModelArtifactVerifier.verifyAllowlisted(
            entry = entry.copy(size = 0),
            actualSize = samplePayload.size.toLong(),
            actualSha256 = ModelArtifactVerifier.sha256Hex(samplePayload),
        )
        assertTrue(outcome is ModelArtifactVerifier.VerifyOutcome.Failed)
        assertTrue((outcome as ModelArtifactVerifier.VerifyOutcome.Failed).reason.contains("no pinned size"))
    }

    @Test
    fun verifyAllowlisted_and_verifyOrMarkUnverified_reject_html_body() {
        val html = "<!DOCTYPE html><html><body><h1>404 Not Found</h1></body></html>".toByteArray(Charsets.UTF_8)
        assertTrue(ModelArtifactVerifier.looksLikeHtml(html))

        val htmlHash = ModelArtifactVerifier.sha256Hex(html)
        val entrySizedForHtml = entry.copy(size = html.size.toLong(), sha256 = htmlHash)
        val outcome = ModelArtifactVerifier.verifyAllowlisted(
            entry = entrySizedForHtml,
            actualSize = html.size.toLong(),
            actualSha256 = htmlHash,
            headerSample = html,
        )
        assertTrue(outcome is ModelArtifactVerifier.VerifyOutcome.Failed)
        val failed = outcome as ModelArtifactVerifier.VerifyOutcome.Failed
        assertEquals(ModelArtifactVerifier.MISMATCH_MESSAGE, failed.userMessage)
        assertTrue(failed.reason.contains("HTML"))

        val allowlist = ModelAllowlist(appVersion = "1.0.12", models = listOf(entry))
        val unallowlistedHtml = ModelArtifactVerifier.verifyOrMarkUnverified(
            allowlist = allowlist,
            actualSize = html.size.toLong(),
            actualSha256 = htmlHash,
            sourceUrl = "https://example.test/models/kokoro.onnx",
            headerSample = html,
        )
        assertTrue(unallowlistedHtml is ModelArtifactVerifier.VerifyOutcome.Failed)
    }

    @Test
    fun verifyOrMarkUnverified_marks_unknown_import_unverified_with_hash() {
        val allowlist = ModelAllowlist(appVersion = "1.0.12", models = listOf(entry))
        val customBytes = "GGUF-custom-local-model".toByteArray(Charsets.UTF_8)
        val customHash = ModelArtifactVerifier.sha256Hex(customBytes)

        val outcome = ModelArtifactVerifier.verifyOrMarkUnverified(
            allowlist = allowlist,
            actualSize = customBytes.size.toLong(),
            actualSha256 = customHash,
            headerSample = customBytes,
        )
        assertTrue(outcome is ModelArtifactVerifier.VerifyOutcome.Unverified)
        val unverified = outcome as ModelArtifactVerifier.VerifyOutcome.Unverified
        assertEquals(customHash, unverified.sha256)
        assertEquals(customBytes.size.toLong(), unverified.actualSize)
    }

    @Test
    fun allowlist_parses_versioned_json_and_preserves_reserved_fields() {
        val jsonText = """
            {
              "schemaVersion": 1,
              "appVersion": "1.0.12",
              "models": [
                {
                  "name": "qwen-coder.gguf",
                  "url": "https://example.test/models/qwen-coder.gguf",
                  "sha256": "$sampleSha256",
                  "size": ${samplePayload.size},
                  "kind": "gguf",
                  "minDeviceMemoryInGb": 6,
                  "estimatedPeakMemoryInBytes": 2147483648,
                  "llmSupportImage": false,
                  "llmSupportAudio": false,
                  "llmSupportThinking": true,
                  "commitHash": "abcdef123456",
                  "defaultConfig": {
                    "topK": 40,
                    "topP": 0.95,
                    "temperature": 0.2,
                    "maxTokens": 2048,
                    "accelerators": ["GPU", "CPU"]
                  }
                }
              ]
            }
        """.trimIndent()

        val parsed = ModelAllowlist.parse(jsonText)
        assertEquals("1.0.12", parsed.appVersion)
        val found = parsed.findByUrl("https://example.test/models/qwen-coder.gguf")
        assertNotNull(found)
        assertEquals(ModelArtifactKind.GGUF, found?.kind)
        assertEquals(6, found?.minDeviceMemoryInGb)
        assertEquals(2147483648L, found?.estimatedPeakMemoryInBytes)
        assertEquals(true, found?.llmSupportThinking)
        assertEquals("abcdef123456", found?.commitHash)
        assertEquals(listOf("GPU", "CPU"), found?.defaultConfig?.accelerators)
        assertNull(ModelArtifactVerifier.normalizeSha256("not-a-sha256"))
        assertFalse(ModelArtifactVerifier.looksLikeHtml("GGUF".toByteArray()))
    }
}
