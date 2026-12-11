package dev.lattice.edge.horus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SkillUpdatesTest {
    private val m = "756879db2cae6ca3c77057c70c10d65ba89968d817a46c94a1ff234686d74dc7"
    private val b = "1bbef73e7b305d7900c6f93f6818404451b3defccee25a07800b8d0fc9846e62"

    // Shape copied from the deployed Worker's SKILLS_JSON.
    private val index = """
        {"kind":"horus-skills-index","signed":false,"skills":[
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

    @Test fun rejectsWrongKind() {
        assertThrows(IllegalArgumentException::class.java) { SkillUpdates.parseIndex("""{"kind":"x","skills":[]}""".encodeToByteArray()) }
    }
}
