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

    @Test fun only_the_published_file_name_matches() {
        assertTrue(DecisionModels.isModelName("embeddinggemma-2-740m.litertlm"))
        assertTrue(DecisionModels.isModelName("Downloads/EmbeddingGemma-2-740M.litertlm"))
        assertFalse(DecisionModels.isModelName("embeddinggemma-2-text-270m.litertlm"))
        assertFalse(DecisionModels.isModelName("gemma-4-e2b.litertlm"))
        assertFalse(DecisionModels.isModelName(null))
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
