package dev.lattice.edge.horus

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Skill bundles pulled from horus.pathofphi.com/skills.json. The manifest and bundle are checked
 * against the sha256 in their URLs, and every file inside the bundle is checked against the
 * manifest's byte count and sha256 before anything is written. Files are written to a temp path then
 * renamed, so a half download never replaces a working skill.
 */
class SkillStore(ctx: Context, private val client: HorusClient) {
    private val root = File(ctx.filesDir, "horus-skills")
    private val ledger = File(root, "installed.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    @Serializable
    private data class Row(val name: String, val version: String, val bundleSha: String, val manifestSha: String)

    @Synchronized
    fun installed(): List<InstalledSkill> = rows().map { InstalledSkill(it.name, it.version, it.bundleSha) }

    private fun rows(): List<Row> =
        runCatching { json.decodeFromString<List<Row>>(ledger.readText()) }.getOrDefault(emptyList())

    /** Blocking: call from Dispatchers.IO. */
    fun plan(): List<SkillPlanItem> = SkillUpdates.plan(client.skillIndex(), installed())

    /** Blocking: downloads, verifies and installs one skill. Returns the bundle's sha256_12. */
    @Synchronized
    fun apply(entry: SkillEntry): String {
        require(SkillUpdates.isAcceptable(entry)) { "skill entry is not content-addressed on the Horus origin" }
        val manifestBytes = client.fetchVerified(entry.manifestUrl, 256L * 1024)
        val bundle = client.fetchVerified(entry.bundleUrl)
        SkillManifestVerifier.verify(bundle, SkillManifest.parse(manifestBytes))
        val dir = File(root, entry.name).apply { mkdirs() }
        writeAtomic(File(dir, "manifest.json"), manifestBytes)
        writeAtomic(File(dir, "bundle.zip"), bundle)
        val next = rows().filterNot { it.name == entry.name } +
            Row(entry.name, entry.version, entry.bundleSha!!, entry.manifestSha!!)
        root.mkdirs()
        writeAtomic(ledger, json.encodeToString(next).encodeToByteArray())
        return HorusTrust.sha256x12(bundle)
    }

    fun bundleFile(name: String): File = File(File(root, name), "bundle.zip")

    private fun writeAtomic(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + ".part")
        tmp.writeBytes(bytes)
        check(tmp.renameTo(target)) { "could not move ${tmp.name} into place" }
    }
}
