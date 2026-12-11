package dev.lattice.edge.decision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DecisionModelsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun every_embeddinggemma_name_is_a_decision_bundle() {
        val names = listOf(
            "embeddinggemma-2-740m.litertlm",
            "Downloads/EmbeddingGemma-2-740M.litertlm",
            "embeddinggemma-2-740m (1).litertlm",
            "embeddinggemma-2-740m-1.litertlm",
            "embeddinggemma-2-740m - Copy.litertlm",
            "embeddinggemma-2-740m.litertlm.crdownload",
            "embeddinggemma-2-740m_Google_Tensor_G5.litertlm",
            "embeddinggemma-2-text-270m.litertlm",
            "embeddinggemma-2-text-vision-440m.litertlm",
            "embedding_gemma.litertlm",
            "  Embedding-Gemma-2.litertlm  ",
        )
        for (n in names) assertTrue(n, DecisionModels.isDecisionBundle(n))
    }

    @Test fun chat_models_and_unknown_names_are_not_decision_bundles() {
        val names = listOf(
            "gemma-4-e2b.litertlm", "gemma-3n-E2B-it.litertlm", "gemma.litertlm", "imported.litertlm",
            "my-embeddinggemma-notes.litertlm", "", "   ",
        )
        for (n in names) assertFalse(n, DecisionModels.isDecisionBundle(n))
        assertFalse(DecisionModels.isDecisionBundle(null))
        assertFalse(DecisionModels.isDecisionBundle(null, DecisionModels.BYTES - 1))
        assertFalse(DecisionModels.isDecisionBundle("gemma.litertlm", DecisionModels.BYTES + 1))
    }

    @Test fun a_missing_name_or_a_renamed_file_is_caught_by_its_published_size() {
        assertTrue(DecisionModels.isDecisionBundle(null, DecisionModels.BYTES))
        assertTrue(DecisionModels.isDecisionBundle("imported.litertlm", DecisionModels.BYTES))
        assertTrue(DecisionModels.isDecisionBundle("model.litertlm", DecisionModels.BYTES))
    }

    @Test fun the_download_address_ends_in_the_published_file_name() {
        assertTrue(DecisionModels.URL.startsWith("https://huggingface.co/"))
        assertTrue(DecisionModels.URL.endsWith("/" + DecisionModels.FILE_NAME))
        assertEquals(64, DecisionModels.SHA256.length)
    }

    @Test fun installed_needs_a_file_of_plausible_size() {
        val models = tmp.newFolder("models")
        assertNull(DecisionModels.installed(models))
        val dir = DecisionModels.dir(models).also { it.mkdirs() }
        File(dir, DecisionModels.FILE_NAME).writeBytes(ByteArray(10))
        assertNull(DecisionModels.installed(models))
    }

    @Test fun invalid_reasons_cover_truncated_and_error_pages() {
        assertNotNull(DecisionModels.invalidReason(10, 'L'.code))
        assertNotNull(DecisionModels.invalidReason(DecisionModels.BYTES, '<'.code))
        assertNotNull(DecisionModels.invalidReason(DecisionModels.BYTES, '{'.code))
        assertNull(DecisionModels.invalidReason(DecisionModels.BYTES, 'L'.code))
    }

    @Test fun sha256_is_lower_case_hex_of_the_content() {
        val f = tmp.newFile("a.bin").also { it.writeText("abc") }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", DecisionModels.sha256(f))
    }

    @Test fun a_file_of_the_wrong_size_fails_the_checksum_check_without_hashing_it() {
        val f = tmp.newFile("small.bin").also { it.writeText("abc") }
        assertTrue(DecisionModels.checksumProblem(f)!!.contains("bytes"))
    }
}
