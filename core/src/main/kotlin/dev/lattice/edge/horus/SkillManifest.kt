package dev.lattice.edge.horus

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/** One file named in a skill manifest. [bytes] and [sha256] are the values the manifest promises. */
data class SkillFile(val path: String, val bytes: Long, val sha256: String)

/**
 * The `files` list of a skill manifest (the deployed manifest also has `base`, `zip`, `version` and
 * other fields; the listed files are the ones that must be checked). The paths are relative and must
 * name the entries inside the bundle zip.
 */
data class SkillManifest(val files: List<SkillFile>) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val SHA = Regex("^[0-9a-f]{64}$")

        const val MAX_FILES = 512
        const val MAX_FILE_BYTES = 8L * 1024 * 1024
        const val MAX_TOTAL_BYTES = 64L * 1024 * 1024
        private const val MAX_PATH = 512

        /** Parses and validates a manifest. Throws [IllegalArgumentException] with the reason. */
        fun parse(bytes: ByteArray): SkillManifest {
            val root = runCatching { json.parseToJsonElement(bytes.decodeToString()).jsonObject }
                .getOrElse { throw IllegalArgumentException("manifest is not a JSON object") }
            val arr = root["files"]?.jsonArray
                ?: throw IllegalArgumentException("manifest has no files")
            require(arr.size in 1..MAX_FILES) { "manifest must list 1..$MAX_FILES files" }
            val out = ArrayList<SkillFile>(arr.size)
            val seen = HashSet<String>()
            var total = 0L
            for (el in arr) {
                val o = el.jsonObject
                val path = o["path"]?.jsonPrimitive?.takeIf { it.isString }?.content
                    ?: throw IllegalArgumentException("manifest file has no path")
                val sha = o["sha256"]?.jsonPrimitive?.takeIf { it.isString }?.content
                    ?: throw IllegalArgumentException("manifest file has no sha256: $path")
                val count = o["bytes"]?.jsonPrimitive?.content?.toLongOrNull()
                    ?: throw IllegalArgumentException("manifest file has no byte count: $path")
                require(SHA.matches(sha)) { "bad sha256 for $path" }
                require(count in 0..MAX_FILE_BYTES) { "bad byte count for $path" }
                require(isSafePath(path)) { "unsafe path in the manifest: $path" }
                require(seen.add(path)) { "duplicate path in the manifest: $path" }
                total += count
                require(total <= MAX_TOTAL_BYTES) { "manifest lists more than $MAX_TOTAL_BYTES bytes" }
                out += SkillFile(path, count, sha)
            }
            return SkillManifest(out)
        }

        /** A relative path with no empty, `.` or `..` segment, no backslash and no control characters. */
        fun isSafePath(path: String): Boolean =
            path.length in 1..MAX_PATH && !path.startsWith("/") && !path.endsWith("/") &&
                !path.contains('\\') && path.none { it.code < 0x20 } &&
                path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }
}

/**
 * Checks the downloaded bundle against the manifest before install: every listed path must appear
 * once in the zip, with the promised byte count and sha256, and the zip may not add files the
 * manifest does not name. Directory entries are allowed but are not counted as files.
 */
object SkillManifestVerifier {
    const val MAX_ENTRIES = 2048

    /** Throws [IllegalArgumentException] if the bundle does not match [manifest]. */
    fun verify(bundle: ByteArray, manifest: SkillManifest) {
        val expected = manifest.files.associateBy { it.path }
        val seen = HashSet<String>()
        var entries = 0
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bundle)).use { zin ->
            while (true) {
                val entry = zin.nextEntry ?: break
                entries++
                require(entries <= MAX_ENTRIES) { "bundle has too many entries" }
                val name = entry.name
                if (entry.isDirectory) {
                    val dir = name.removeSuffix("/")
                    require(name.endsWith("/") && SkillManifest.isSafePath(dir)) {
                        "unsafe directory in the bundle: $name"
                    }
                    continue
                }
                require(SkillManifest.isSafePath(name)) { "unsafe path in the bundle: $name" }
                require(seen.add(name)) { "duplicate file in the bundle: $name" }
                val want = expected[name] ?: throw IllegalArgumentException("file not in the manifest: $name")
                val data = readEntry(zin, want.bytes, name)
                total += data.size
                require(total <= SkillManifest.MAX_TOTAL_BYTES) { "bundle is larger than the manifest allows" }
                require(HorusTrust.sha256Hex(data) == want.sha256) { "sha256 mismatch for $name" }
            }
        }
        val missing = expected.keys - seen
        require(missing.isEmpty()) { "bundle is missing: ${missing.joinToString()}" }
    }

    /** Reads the current entry, stopping one byte past [max] so an overlong entry is detected. */
    private fun readEntry(zin: ZipInputStream, max: Long, name: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var n = 0L
        while (true) {
            val r = zin.read(buf)
            if (r < 0) break
            n += r
            require(n <= max) { "size mismatch for $name" }
            out.write(buf, 0, r)
        }
        require(n == max) { "size mismatch for $name" }
        return out.toByteArray()
    }
}
