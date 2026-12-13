package dev.lattice.edge.horus

import android.content.Context
import dev.lattice.edge.gate.GateResult
import dev.lattice.edge.gate.MacroBundleLoader
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

/**
 * Skill bundles pulled from horus.pathofphi.com/skills.json.
 *
 * The index must carry a detached Ed25519 signature that verifies under the pinned keys before it
 * is parsed or acted on. [apply] reads the beacon first and refuses before any manifest or bundle
 * download when the gate is expired, the light is FR, the beacon is unreachable or unverified, or
 * the range does not permit a local install. It also refuses when the entry is not in the signed
 * index.
 *
 * The manifest and bundle are checked against the sha256 in their anchored URLs. The manifest must
 * also bind the bundle hash (`zip.sha256`), and every file inside the bundle is checked against
 * the manifest's byte count and sha256 before it is stored.
 *
 * Both artifacts are named by their own hash. `installed.json` is the single atomic commit point:
 * it points at one manifest file and one bundle file. A crash before the ledger write leaves only
 * unreferenced files, never a mixed install. Old files are deleted after the ledger commit.
 *
 * Every attempt writes an `InstallTrace/v1` record under `traces/`. The record opens before the
 * first bundle write and closes with the verdict, so a halted attempt leaves an open trace.
 */
class SkillStore(
    private val root: File,
    private val client: HorusClient,
    private val verifier: Ed25519Verifier = TinkEd25519Verifier,
    private val pubkeys: List<String> = HorusTrust.GOLDEN_PUBKEYS,
) {
    /** App wiring: keep skill files under the app's private files directory. */
    constructor(ctx: Context, client: HorusClient) : this(File(ctx.filesDir, "horus-skills"), client)

    private val ledger = File(root, "installed.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    @Serializable
    private data class Row(val name: String, val version: String, val bundleSha: String, val manifestSha: String)

    @Synchronized
    fun installed(): List<InstalledSkill> = rows().map { InstalledSkill(it.name, it.version, it.bundleSha) }

    private fun rows(): List<Row> =
        runCatching { json.decodeFromString<List<Row>>(ledger.readText()) }.getOrDefault(emptyList())

    /** Blocking: call from Dispatchers.IO. Verifies the signed index before it is parsed. */
    fun plan(): List<SkillPlanItem> =
        SkillUpdates.plan(client.skillIndex(verifier, pubkeys), installed(), client.origin)

    /**
     * Blocking: downloads, verifies and installs one skill. Returns the bundle's sha256_12.
     * Throws [SkillInstallRefused] with a distinct [SkillRefusal] when the beacon or the signed
     * index does not permit the install, before any manifest or bundle is fetched.
     */
    @Synchronized
    fun apply(entry: SkillEntry): String {
        require(SkillUpdates.isAcceptable(entry, client.origin)) {
            "skill entry is not content-addressed on the Horus origin"
        }

        // 1. The beacon must permit a local side effect.
        val beacon = client.readBeacon(verifier, pubkeys)
        SkillInstallPolicy.refusal(beacon)?.let { throw it }

        // 2. The entry must come from the index with a valid detached signature.
        val index = try {
            client.skillIndex(verifier, pubkeys)
        } catch (e: SkillIndexRejected) {
            throw SkillInstallRefused(SkillRefusal.INDEX_SIGNATURE, e.message ?: "signed skills index rejected")
        }
        val signed = index.firstOrNull {
            it.name == entry.name && it.manifestUrl == entry.manifestUrl && it.bundleUrl == entry.bundleUrl
        } ?: throw SkillInstallRefused(
            SkillRefusal.NOT_IN_SIGNED_INDEX,
            "skill '${entry.name}' is not in the signed index",
        )

        val manifestSha = SkillUpdates.manifestShaFromUrl(signed.manifestUrl, client.origin)
            ?: error("manifest URL has no sha256")
        val bundleSha = SkillUpdates.artifactShaFromUrl(signed.bundleUrl, client.origin)
            ?: error("bundle URL has no sha256")

        // 3. Only now touch the manifest and bundle. The gates above refuse before anything is
        // written, so a refusal leaves no trace. Open the record before the first bundle byte is
        // written: a process halt after this line leaves an open InstallTrace/v1 record on disk,
        // and a handled failure closes it with the stage.
        val trace = InstallTrace.open(root, signed.name, signed.version, manifestSha, bundleSha)
        var stage = "manifest"
        var verdict: InstallVerdict? = null
        var detail: String? = null
        try {
            val manifestBytes = client.fetchManifest(signed.manifestUrl)
            val manifest = SkillManifest.parse(manifestBytes)
            manifest.requireBundle(bundleSha)

            stage = "bundle"
            val bundle = client.fetchArtifact(signed.bundleUrl, SkillManifest.MAX_TOTAL_BYTES)
            SkillManifestVerifier.verify(bundle, manifest)
            stage = "macro_bundle"
            verifyEmbeddedMacroBundles(bundle)

            val dir = File(root, signed.name).apply { mkdirs() }
            val manifestFile = File(dir, "$manifestSha.manifest.json")
            val bundleFile = File(dir, "$bundleSha.zip")
            stage = "write"
            writeAtomic(manifestFile, manifestBytes)
            writeAtomic(bundleFile, bundle)

            stage = "ledger"
            val next = rows().filterNot { it.name == signed.name } +
                Row(signed.name, signed.version, bundleSha, manifestSha)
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

    private fun verifyEmbeddedMacroBundles(bundle: ByteArray) {
        ZipInputStream(ByteArrayInputStream(bundle)).use { zin ->
            while (true) {
                val zipEntry = zin.nextEntry ?: break
                if (zipEntry.isDirectory) continue
                val fileName = zipEntry.name.substringAfterLast('/')
                if (fileName == "macro-bundle.json") {
                    // The manifest check above already bounded every file at MAX_FILE_BYTES.
                    val rawJson = zin.readBytes().decodeToString()
                    when (val res = MacroBundleLoader.loadAndVerify(rawJson)) {
                        is GateResult.Pass -> Unit
                        is GateResult.HardStop -> throw IllegalArgumentException(
                            "MacroBundleGate rejected ${zipEntry.name} (${res.failure.gateId}/${res.failure.code}): ${res.failure.message}"
                        )
                    }
                }
            }
        }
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
