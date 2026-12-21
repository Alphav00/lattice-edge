package dev.lattice.edge.horus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillUpdatesTest {
    private val m = "756879db2cae6ca3c77057c70c10d65ba89968d817a46c94a1ff234686d74dc7"
    private val b = "1bbef73e7b305d7900c6f93f6818404451b3defccee25a07800b8d0fc9846e62"

    // Shape copied from the deployed index on 2026-12-13 (the manifest has no extension).
    private val index = """
        {"kind":"horus-skills-index","signed":false,"note":"Unsigned convenience index. Verify each manifest by its sha256 path before use.","skills":[
          {"name":"master-blok-generator","version":"0.2",
           "manifest":"https://horus.pathofphi.com/v1/manifests/$m",
           "bundle":"https://horus.pathofphi.com/v1/artifacts/$b.zip"},
          {"name":"off-origin","version":"1","manifest":"https://evil.example/v1/manifests/$m","bundle":"https://evil.example/v1/artifacts/$b.zip"},
          {"name":"no-sha","version":"1","manifest":"https://horus.pathofphi.com/v1/manifests/latest","bundle":"https://horus.pathofphi.com/v1/artifacts/x.zip"}
        ]}
    """.trimIndent().encodeToByteArray()

    @Test fun keepsOnlyContentAddressedEntriesOnTheOrigin() {
        val entries = SkillUpdates.parseIndex(index)
        assertEquals(listOf("master-blok-generator"), entries.map { it.name })
        assertEquals(m, entries[0].manifestSha)
        assertEquals(b, entries[0].bundleSha)
    }

    @Test fun planMarksInstallUpdateCurrent() {
        val e = SkillUpdates.parseIndex(index)
        assertEquals(SkillAction.INSTALL, SkillUpdates.plan(e, emptyList())[0].action)
        assertEquals(SkillAction.UPDATE, SkillUpdates.plan(e, listOf(InstalledSkill("master-blok-generator", "0.1", "0".repeat(64))))[0].action)
        assertEquals(SkillAction.CURRENT, SkillUpdates.plan(e, listOf(InstalledSkill("master-blok-generator", "0.2", b)))[0].action)
    }

    @Test fun followsTheDeployedUrlShapes() {
        val base = "https://horus.pathofphi.com"
        assertEquals(m, SkillUpdates.shaFromUrl("$base/v1/manifests/$m"))
        assertEquals(b, SkillUpdates.shaFromUrl("$base/v1/artifacts/$b.zip"))
        assertEquals(b, SkillUpdates.shaFromUrl("$base/v1/artifacts/$b.gguf"))
        // The live Worker: 400 "manifests take no extension" / 400 "artifact needs an extension".
        assertNull(SkillUpdates.shaFromUrl("$base/v1/manifests/$m.json"))
        assertNull(SkillUpdates.shaFromUrl("$base/v1/artifacts/$b"))
        assertNull(SkillUpdates.shaFromUrl("$base/v1/manifests/$m.zip"))
        assertNull(SkillUpdates.shaFromUrl("$base/v1/artifacts/$b.tar.gz"))
        assertNull(SkillUpdates.shaFromUrl("$base/v1/manifests/latest"))
        assertNull(SkillUpdates.shaFromUrl("$base/v1/manifests/${m.uppercase()}"))
    }

    @Test fun rejectsPathsThatOnlyLookLikeARoute() {
        val base = HorusTrust.ORIGIN
        val smuggled = listOf(
            "$base/other/route?/v1/manifests/$m",
            "$base/foo/v1/manifests/$m",
            "$base/v1/manifests/$m?x=1",
            "$base/v1/manifests/$m#frag",
            "$base//v1/manifests/$m",
            "$base/v1/manifests/$m/extra",
            "https://horus.pathofphi.com.evil/v1/manifests/$m",
        )
        for (url in smuggled) assertNull(url, SkillUpdates.manifestShaFromUrl(url))
        assertNull(SkillUpdates.artifactShaFromUrl("$base/foo/v1/artifacts/$b.zip"))
        assertNull(SkillUpdates.artifactShaFromUrl("$base/v1/artifacts/$b.zip?x=1"))
        assertNull(SkillUpdates.artifactShaFromUrl("$base/v1/artifacts/$b.zip/extra"))
    }

    @Test fun anEntryCannotUseASmuggledUrlOrSwapRoles() {
        val base = HorusTrust.ORIGIN
        assertFalse(SkillUpdates.isAcceptable(SkillEntry("x", "1", "$base/foo/v1/manifests/$m", "$base/v1/artifacts/$b.zip")))
        assertFalse(SkillUpdates.isAcceptable(SkillEntry("x", "1", "$base/v1/manifests/$m", "$base/foo/v1/artifacts/$b.zip")))
        assertFalse(SkillUpdates.isAcceptable(SkillEntry("x", "1", "$base/other/route?/v1/manifests/$m", "$base/v1/artifacts/$b.zip")))
        assertFalse(SkillUpdates.isAcceptable(SkillEntry("x", "1", "$base/v1/artifacts/$b.zip", "$base/v1/artifacts/$b.zip")))
        assertFalse(SkillUpdates.isAcceptable(SkillEntry("x", "1", "$base/v1/manifests/$m", "$base/v1/manifests/$m")))
    }

    @Test fun aSkillCannotTakeTheTraceFolderName() {
        val base = HorusTrust.ORIGIN
        // A skill named "traces" would install into the trace folder, and its cleanup would delete every trace.
        assertFalse(SkillUpdates.isAcceptable(SkillEntry(InstallTrace.DIR, "1", "$base/v1/manifests/$m", "$base/v1/artifacts/$b.zip")))
        assertTrue(SkillUpdates.isAcceptable(SkillEntry("traces-tool", "1", "$base/v1/manifests/$m", "$base/v1/artifacts/$b.zip")))
    }

    @Test fun rejectsAnIndexWithNoSkillsArray() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            SkillUpdates.parseIndex("""{"kind":"horus-skills-index"}""".encodeToByteArray())
        }
        assertEquals("missing skills array", e.message)
    }

    @Test fun rejectsWrongKind() {
        assertThrows(IllegalArgumentException::class.java) { SkillUpdates.parseIndex("""{"kind":"x","skills":[]}""".encodeToByteArray()) }
    }
}
