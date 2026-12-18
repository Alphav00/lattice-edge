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
            // Prefixed copies (#266 item 4): "contains", not "starts with".
            "Copy of embeddinggemma-2-text-270m.litertlm",
            "google_embeddinggemma-2-740m.litertlm",
            "my-embeddinggemma-notes.litertlm",
        )
        for (n in names) assertTrue(n, DecisionModels.isDecisionBundle(n))
    }

    @Test fun chat_models_and_unknown_names_are_not_decision_bundles() {
        val names = listOf(
            "gemma-4-e2b.litertlm", "gemma-3n-E2B-it.litertlm", "gemma.litertlm", "imported.litertlm",
            "gemma-embedding-notes.litertlm", "", "   ",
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

    /** A sparse file of [length] bytes that starts with [head]; no real disk is used past the header. */
    private fun sparse(name: String, head: String, length: Long = DecisionModels.MIN_BYTES + 1): File =
        tmp.newFile(name).also { f ->
            java.io.RandomAccessFile(f, "rw").use { it.write(head.toByteArray(Charsets.US_ASCII)); it.setLength(length) }
        }

    /** #266: a wrong file named like the decision model must fail validation, so it never replaces a working one. */
    @Test fun validate_refuses_files_without_the_litertlm_header() {
        assertNotNull(DecisionModels.validate(sparse("embeddinggemma-x.gguf", "GGUF\u0003\u0000\u0000\u0000")))
        assertNotNull(DecisionModels.validate(sparse("embeddinggemma-x.tflite", "\u0018\u0000\u0000\u0000TFL3")))
        assertNotNull(DecisionModels.validate(sparse("embeddinggemma-x.pdf", "%PDF-1.7")))
        assertNotNull(DecisionModels.validate(sparse("embeddinggemma-x.litertlm", "LITERT")))
    }

    @Test fun validate_accepts_a_litertlm_bundle_of_the_published_size() {
        assertNull(DecisionModels.validate(sparse(DecisionModels.FILE_NAME, "LITERTLM\u0001\u0000\u0000\u0000", length = DecisionModels.BYTES)))
    }

    /** #266 item 1: the 270M file (165 MB) or a sibling build passes the header check but is not the pinned build. */
    @Test fun validate_refuses_a_litertlm_bundle_of_another_size_and_names_its_size() {
        val reason = DecisionModels.validate(sparse("embeddinggemma-2-text-270m.litertlm", "LITERTLM", length = 164_917_248L))
        assertNotNull(reason)
        assertTrue(reason!!, reason.contains("164917248 bytes"))
        assertNotNull(DecisionModels.validate(sparse(DecisionModels.FILE_NAME, "LITERTLM", length = DecisionModels.BYTES + 1)))
    }

    /** #266 items 2 and 4: where a picked file goes, from its name and the picker's size, before any copy. */
    @Test fun route_table_for_the_chat_card() {
        val pub = DecisionModels.BYTES
        val d = DecisionModels.ImportRoute.Decision
        val c = DecisionModels.ImportRoute.Chat
        val cases: List<Triple<String?, Long?, Any>> = listOf(
            Triple(DecisionModels.FILE_NAME, pub, d),
            Triple(DecisionModels.FILE_NAME, null, d),
            Triple("embeddinggemma-2-740m (1).litertlm", pub, d),
            Triple("embeddinggemma-2-740m-1.litertlm", pub, d),
            Triple("embeddinggemma-2-740m - Copy.litertlm", pub, d),
            Triple("Copy of embeddinggemma-2-740m.litertlm", pub, d),
            Triple("model.litertlm", pub, d),
            Triple(null, pub, d),
            Triple("gemma-4-e2b.litertlm", 2_600_000_000L, c),
            Triple(null, null, c),
            Triple(null, 2_600_000_000L, c),
        )
        for ((name, size, want) in cases) assertEquals("$name / $size", want, DecisionModels.route(name, size))
        for (name in listOf("embeddinggemma-2-text-270m.litertlm", "embeddinggemma-2-740m_Google_Tensor_G5.litertlm", "embeddinggemma-x.gguf")) {
            val r = DecisionModels.route(name, 164_917_248L)
            assertTrue(name, r is DecisionModels.ImportRoute.Refuse)
            assertTrue((r as DecisionModels.ImportRoute.Refuse).message.contains("164917248 bytes"))
        }
    }

    @Test fun route_for_the_decision_card_refuses_a_known_wrong_size_before_the_copy() {
        assertEquals(DecisionModels.ImportRoute.Decision, DecisionModels.routeForDecisionCard(DecisionModels.BYTES))
        assertEquals(DecisionModels.ImportRoute.Decision, DecisionModels.routeForDecisionCard(null))
        assertTrue(DecisionModels.routeForDecisionCard(164_917_248L) is DecisionModels.ImportRoute.Refuse)
        assertTrue(DecisionModels.routeForDecisionCard(2_600_000_000L) is DecisionModels.ImportRoute.Refuse)
    }

    @Test fun validate_still_refuses_a_truncated_litertlm_file() {
        assertNotNull(DecisionModels.validate(sparse("t.litertlm", "LITERTLM", length = 1_000)))
    }

    @Test fun header_reason_needs_all_eight_magic_bytes() {
        assertNull(DecisionModels.headerReason("LITERTLM".toByteArray()))
        assertNotNull(DecisionModels.headerReason("LITERTL".toByteArray()))
        assertNotNull(DecisionModels.headerReason(ByteArray(0)))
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
