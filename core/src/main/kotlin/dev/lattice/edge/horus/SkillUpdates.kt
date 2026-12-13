package dev.lattice.edge.horus

import dev.lattice.edge.gate.ZeroPlaceholderGate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One entry of https://horus.pathofphi.com/skills.json. */
data class SkillEntry(val name: String, val version: String, val manifestUrl: String, val bundleUrl: String) {
    /** The sha256 hex the URL path promises for the manifest bytes. */
    val manifestSha: String? get() = SkillUpdates.manifestShaFromUrl(manifestUrl)
    val bundleSha: String? get() = SkillUpdates.artifactShaFromUrl(bundleUrl)
}

/** What is on the phone now, one per skill name. */
data class InstalledSkill(val name: String, val version: String, val bundleSha: String)

enum class SkillAction { INSTALL, UPDATE, CURRENT }

data class SkillPlanItem(val entry: SkillEntry, val action: SkillAction, val installed: InstalledSkill?)

/**
 * The index is unsigned (the Worker says so), so trust comes from content addressing. The deployed
 * Worker fixes the two URL shapes: a manifest is `/v1/manifests/<sha256>` and takes no extension
 * (`400 manifests take no extension`), an artifact is `/v1/artifacts/<sha256>.<ext>` and needs one
 * (`400 artifact needs an extension`). Nothing is stored unless the bytes match the sha in the URL.
 * Only URLs on the Horus origin are accepted.
 */
object SkillUpdates {
    private val json = Json { ignoreUnknownKeys = true }
    private val MANIFEST = Regex("/v1/manifests/([0-9a-f]{64})$")
    private val ARTIFACT = Regex("/v1/artifacts/([0-9a-f]{64})\\.[A-Za-z0-9]{1,16}$")
    private val NAME = Regex("^[a-z0-9][a-z0-9-]{0,63}$")

    fun manifestShaFromUrl(url: String): String? = MANIFEST.find(url)?.groupValues?.get(1)
    fun artifactShaFromUrl(url: String): String? = ARTIFACT.find(url)?.groupValues?.get(1)
    fun shaFromUrl(url: String): String? = manifestShaFromUrl(url) ?: artifactShaFromUrl(url)

    fun parseIndex(bytes: ByteArray): List<SkillEntry> {
        val root = json.parseToJsonElement(bytes.decodeToString()).jsonObject
        require(root["kind"]?.jsonPrimitive?.content == "horus-skills-index") { "not a horus-skills-index" }
        return root["skills"]!!.jsonArray.mapNotNull { el ->
            val o = el.jsonObject
            val entry = SkillEntry(
                name = o["name"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                version = o["version"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                manifestUrl = o["manifest"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                bundleUrl = o["bundle"]?.jsonPrimitive?.content ?: return@mapNotNull null,
            )
            entry.takeIf { isAcceptable(it) }
        }
    }

    fun isAcceptable(e: SkillEntry): Boolean =
        NAME.matches(e.name) &&
            e.manifestUrl.startsWith(HorusTrust.ORIGIN + "/") && e.bundleUrl.startsWith(HorusTrust.ORIGIN + "/") &&
            e.manifestSha != null && e.bundleSha != null &&
            ZeroPlaceholderGate.scanText(e.name, "skill.name") == null &&
            ZeroPlaceholderGate.scanText(e.version, "skill.version") == null &&
            ZeroPlaceholderGate.scanText(e.manifestUrl, "skill.manifestUrl") == null &&
            ZeroPlaceholderGate.scanText(e.bundleUrl, "skill.bundleUrl") == null

    fun plan(index: List<SkillEntry>, installed: List<InstalledSkill>): List<SkillPlanItem> {
        val byName = installed.associateBy { it.name }
        return index.map { e ->
            val have = byName[e.name]
            val action = when {
                have == null -> SkillAction.INSTALL
                have.bundleSha != e.bundleSha -> SkillAction.UPDATE
                else -> SkillAction.CURRENT
            }
            SkillPlanItem(e, action, have)
        }
    }

    /** True only when [bytes] hash to the sha256 named in [url]. */
    fun matches(url: String, bytes: ByteArray): Boolean =
        shaFromUrl(url)?.let { it == HorusTrust.sha256Hex(bytes) } ?: false
}
