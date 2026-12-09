package dev.lattice.edge.horus

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One entry of https://horus.pathofphi.com/skills.json. */
data class SkillEntry(val name: String, val version: String, val manifestUrl: String, val bundleUrl: String) {
    /** The sha256 hex the URL path promises for the manifest bytes. */
    val manifestSha: String? get() = SkillUpdates.shaFromUrl(manifestUrl)
    val bundleSha: String? get() = SkillUpdates.shaFromUrl(bundleUrl)
}

/** What is on the phone now, one per skill name. */
data class InstalledSkill(val name: String, val version: String, val bundleSha: String)

enum class SkillAction { INSTALL, UPDATE, CURRENT }

data class SkillPlanItem(val entry: SkillEntry, val action: SkillAction, val installed: InstalledSkill?)

/**
 * The index is unsigned (the Worker says so), so trust comes from content addressing: every manifest
 * and bundle URL ends in the sha256 of its bytes, and nothing is stored unless the bytes match.
 * Only URLs on the Horus origin are accepted.
 */
object SkillUpdates {
    private val json = Json { ignoreUnknownKeys = true }
    private val SHA_IN_PATH = Regex("/([0-9a-f]{64})(?:\\.zip)?$")
    private val NAME = Regex("^[a-z0-9][a-z0-9-]{0,63}$")

    fun shaFromUrl(url: String): String? = SHA_IN_PATH.find(url)?.groupValues?.get(1)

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
            e.manifestSha != null && e.bundleSha != null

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
