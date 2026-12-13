package dev.lattice.edge.horus

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Skill bundles pulled from horus.pathofphi.com/skills.json. The index must carry a detached
 * signature that verifies under the pinned keys, the manifest and bundle are checked against the
 * sha256 in their URLs, and every file inside the bundle is checked against the manifest's byte
 * count and sha256 before anything is written. Files are written to a temp path then renamed, so a
 * half download never replaces a working skill.
 *
 * [apply] reads the beacon first and refuses before any manifest or bundle download when the gate
 * is expired, the light is FR, or the range does not permit a local install. It also refuses when
 * the entry is not in the signed index.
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
        SkillUpdates.plan(client.skillIndex(verifier, pubkeys), installed())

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

        // 3. Only now touch the manifest and bundle.
        val manifestBytes = client.fetchVerified(signed.manifestUrl, 256L * 1024)
        val bundle = client.fetchVerified(signed.bundleUrl)
        SkillManifestVerifier.verify(bundle, SkillManifest.parse(manifestBytes))
        val dir = File(root, signed.name).apply { mkdirs() }
        writeAtomic(File(dir, "manifest.json"), manifestBytes)
        writeAtomic(File(dir, "bundle.zip"), bundle)
        val next = rows().filterNot { it.name == signed.name } +
            Row(signed.name, signed.version, signed.bundleSha!!, signed.manifestSha!!)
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
