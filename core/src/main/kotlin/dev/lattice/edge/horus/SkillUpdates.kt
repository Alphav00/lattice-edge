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
 * HorusClient verifies a detached Ed25519 signature over the exact /skills.json bytes before this
 * parser sees them. Content addressing adds a second layer: every manifest and bundle URL ends in
 * the sha256 of its bytes, and nothing is stored unless the bytes match. The deployed Worker fixes
 * the two URL shapes: a manifest is `/v1/manifests/<sha256>` and takes no extension
 * (`400 manifests take no extension`), an artifact is `/v1/artifacts/<sha256>.<ext>` and needs one
 * (`400 artifact needs an extension`).
 *
 * Both shapes are anchored to the exact path after the origin. A prefix, a query or a suffix cannot
 * hide a route inside another path. A manifest URL must match the manifest shape and a bundle URL
 * the artifact shape, so the two roles cannot be swapped.
 */
object SkillUpdates {
    private val json = Json { ignoreUnknownKeys = true }
    private val MANIFEST = Regex("^/v1/manifests/([0-9a-f]{64})$")
    private val ARTIFACT = Regex("^/v1/artifacts/([0-9a-f]{64})\\.[A-Za-z0-9]{1,16}$")
    private val NAME = Regex("^[a-z0-9][a-z0-9-]{0,63}$")

    /** The path after [origin], or null when [url] is off-origin. */
    private fun pathOf(url: String, origin: String): String? =
        if (url.startsWith("$origin/")) url.removePrefix(origin) else null

    /** The sha named by a manifest URL. Anchored to the exact path. */
    fun manifestShaFromUrl(url: String, origin: String = HorusTrust.ORIGIN): String? =
        pathOf(url, origin)?.let { MANIFEST.find(it)?.groupValues?.get(1) }

    /** The sha named by a bundle URL. Anchored to the exact path, with one short extension. */
    fun artifactShaFromUrl(url: String, origin: String = HorusTrust.ORIGIN): String? =
        pathOf(url, origin)?.let { ARTIFACT.find(it)?.groupValues?.get(1) }

    fun shaFromUrl(url: String): String? = manifestShaFromUrl(url) ?: artifactShaFromUrl(url)

    fun parseIndex(bytes: ByteArray, origin: String = HorusTrust.ORIGIN): List<SkillEntry> {
        val root = json.parseToJsonElement(bytes.decodeToString()).jsonObject
        require(root["kind"]?.jsonPrimitive?.content == "horus-skills-index") { "not a horus-skills-index" }
        return requireNotNull(root["skills"]) { "missing skills array" }.jsonArray.mapNotNull { el ->
            val o = el.jsonObject
            val entry = SkillEntry(
                name = o["name"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                version = o["version"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                manifestUrl = o["manifest"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                bundleUrl = o["bundle"]?.jsonPrimitive?.content ?: return@mapNotNull null,
            )
            entry.takeIf { isAcceptable(it, origin) }
        }
    }

    /** Names that map onto the skill store's own folders: a skill there would share, and clean up, them. */
    private val RESERVED = setOf(InstallTrace.DIR)

    fun isAcceptable(e: SkillEntry, origin: String = HorusTrust.ORIGIN): Boolean =
        NAME.matches(e.name) && e.name !in RESERVED &&
            manifestShaFromUrl(e.manifestUrl, origin) != null &&
            artifactShaFromUrl(e.bundleUrl, origin) != null &&
            ZeroPlaceholderGate.scanText(e.name, "skill.name") == null &&
            ZeroPlaceholderGate.scanText(e.version, "skill.version") == null &&
            ZeroPlaceholderGate.scanText(e.manifestUrl, "skill.manifestUrl") == null &&
            ZeroPlaceholderGate.scanText(e.bundleUrl, "skill.bundleUrl") == null

    fun plan(
        index: List<SkillEntry>,
        installed: List<InstalledSkill>,
        origin: String = HorusTrust.ORIGIN,
    ): List<SkillPlanItem> {
        val byName = installed.associateBy { it.name }
        return index.map { e ->
            val have = byName[e.name]
            val action = when {
                have == null -> SkillAction.INSTALL
                have.bundleSha != artifactShaFromUrl(e.bundleUrl, origin) -> SkillAction.UPDATE
                else -> SkillAction.CURRENT
            }
            SkillPlanItem(e, action, have)
        }
    }
}
