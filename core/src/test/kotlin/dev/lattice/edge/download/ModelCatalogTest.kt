package dev.lattice.edge.download

import dev.lattice.edge.engine.LiteRtModels
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {
    private val e2b = ModelCatalog.models.first { it.id == "gemma-4-e2b" }
    private val qwen = ModelCatalog.models.first { it.id == "qwen3-5-4b" }

    /** The checked-in allowlist is the only thing that pins a download, so it must list every catalog model. */
    @Test fun allowlistAssetMatchesCatalog() {
        val asset = listOf("app/src/main/assets", "../app/src/main/assets")
            .map { File(it, ModelAllowlistAsset.PATH) }.first { it.isFile }
        val list = ModelAllowlist.parse(asset.readText())
        for (m in ModelCatalog.models) {
            assertEquals("allowlist row for ${m.id}", m.toAllowlistEntry(), list.findByUrl(m.url))
        }
    }

    @Test fun threeModelsWithPinnedLinks() {
        assertEquals(3, ModelCatalog.models.size)
        for (m in ModelCatalog.models) {
            assertTrue(m.url.startsWith("https://huggingface.co/"))
            assertTrue("commit is a full sha", m.commit.matches(Regex("[0-9a-f]{40}")))
            assertNotNull(ModelArtifactVerifier.normalizeSha256(m.sha256))
            // The worker names the file from the URL, so the name must survive that round trip.
            assertEquals(m.file, LiteRtModels.nameFromUrl(m.url))
            assertTrue(!LiteRtModels.isVoiceBundleName(m.file))
        }
        assertEquals(3, ModelCatalog.models.map { it.id }.toSet().size)
    }

    @Test fun capabilityMarks() {
        assertTrue(e2b.vision && e2b.tools)
        assertTrue(!qwen.vision && !qwen.tools && qwen.thinking)
    }

    @Test fun stages() {
        val names = listOf("Gemma-4-E2B-it.litertlm", "other.litertlm")
        assertEquals(ModelCatalog.Stage.ACTIVE, ModelCatalog.stage(e2b, names, "gemma-4-E2B-it.litertlm"))
        assertEquals(ModelCatalog.Stage.INSTALLED, ModelCatalog.stage(e2b, names, "other.litertlm"))
        assertEquals(ModelCatalog.Stage.NOT_INSTALLED, ModelCatalog.stage(qwen, names, "other.litertlm"))
        assertEquals(ModelCatalog.Stage.NOT_INSTALLED, ModelCatalog.stage(e2b, emptyList(), null))
    }

    @Test fun spaceCheckKeepsTenPercentSpare() {
        assertNull(ModelCatalog.spaceProblem(e2b, null))
        assertNull(ModelCatalog.spaceProblem(e2b, 2_900_000_000L))
        assertEquals("Needs 2.8 GB free, 2.7 GB left.", ModelCatalog.spaceProblem(e2b, 2_700_000_000L))
    }
}
