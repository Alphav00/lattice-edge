package dev.lattice.edge.horus

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream

/**
 * Skill bundles pulled from horus.pathofphi.com/skills.json.
 *
 * The manifest and bundle are checked against the sha256 in their URLs. The manifest must also bind
 * the bundle hash (`zip.sha256`), and every file inside the bundle is checked against the manifest's
 * byte count and sha256 before it is stored.
 *
 * Both artifacts are named by their own hash. `installed.json` is the single atomic commit point:
 * it points at one manifest file and one bundle file. A crash before the ledger write leaves only
 * unreferenced files, never a mixed install. Old files are deleted after the ledger commit.
 *
 * Every attempt writes an `InstallTrace/v1` record under `traces/`. The record opens before the
 * first bundle write and closes with the verdict, so a halted attempt leaves an open trace.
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
        val manifestSha = entry.manifestSha ?: error("manifest URL has no sha256")
        val bundleSha = entry.bundleSha ?: error("bundle URL has no sha256")

        // Open the record before the first bundle byte is written. A process halt after this line
        // leaves an open InstallTrace/v1 record on disk; a handled failure closes it with the stage.
        val trace = InstallTrace.open(root, entry.name, entry.version, manifestSha, bundleSha)
        var stage = "manifest"
        var verdict: InstallVerdict? = null
        var detail: String? = null
        try {
            val manifestBytes = client.fetchManifest(entry.manifestUrl)
            val manifest = SkillManifest.parse(manifestBytes)
            // The manifest itself is content-addressed, so this binding survives an unsigned index.
            manifest.requireBundle(bundleSha)

            stage = "bundle"
            val bundle = client.fetchArtifact(entry.bundleUrl, SkillManifest.MAX_TOTAL_BYTES)
            SkillManifestVerifier.verify(bundle, manifest)

            val dir = File(root, entry.name).apply { mkdirs() }
            val manifestFile = File(dir, "$manifestSha.manifest.json")
            val bundleFile = File(dir, "$bundleSha.zip")
            stage = "write"
            writeAtomic(manifestFile, manifestBytes)
            writeAtomic(bundleFile, bundle)

            stage = "ledger"
            val next = rows().filterNot { it.name == entry.name } +
                Row(entry.name, entry.version, bundleSha, manifestSha)
            root.mkdirs()
            writeAtomic(ledger, json.encodeToString(next).encodeToByteArray())

            // The ledger now points at exactly these two files. Remove superseded or partial files.
            stage = "cleanup"
            dir.listFiles()?.forEach { file ->
                if (file != manifestFile && file != bundleFile) file.delete()
            }
            verdict = InstallVerdict.PASS
            return HorusTrust.sha256x12(bundle)
        } catch (t: Throwable) {
            verdict = InstallVerdict.FAIL
            detail = t.message ?: t.javaClass.simpleName
            throw t
        } finally {
            // The verdict exists here: PASS before the return, FAIL before the rethrow.
            verdict?.let { outcome ->
                try {
                    trace.close(outcome, stage, detail)
                } catch (_: Throwable) {
                    // The trace is evidence, not part of the install: a close failure must not
                    // undo a committed install or hide the original exception.
                }
            }
        }
    }

    /** The bundle the ledger points at. Falls back to the old fixed name for pre-upgrade installs. */
    fun bundleFile(name: String): File {
        val dir = File(root, name)
        val sha = rows().firstOrNull { it.name == name }?.bundleSha
        val named = sha?.let { File(dir, "$it.zip") }
        return if (named != null && named.exists()) named else File(dir, "bundle.zip")
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + ".part")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            check(tmp.renameTo(target)) { "could not move ${tmp.name} into place" }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }
}
