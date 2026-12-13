package dev.lattice.edge.horus

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** One file named in a skill manifest. [bytes] and [sha256] are the values the manifest promises. */
data class SkillFile(val path: String, val bytes: Long, val sha256: String)

/**
 * The `files` list of a skill manifest. The deployed manifest also has `base`, `zip`, `version` and
 * other fields; the listed files are the ones that must be checked.
 *
 * [zipSha] is the bundle hash the manifest names. When it is present, the bundle URL must name the
 * same hash, so an unsigned index cannot pair a valid manifest with a different bundle.
 */
data class SkillManifest(val files: List<SkillFile>, val zipSha: String? = null) {
    /** Fails unless this manifest binds exactly [sha] as its bundle. */
    fun requireBundle(sha: String) {
        val bound = requireNotNull(zipSha) { "manifest does not name its zip bundle" }
        require(bound == sha) { "manifest zip sha does not match the bundle URL" }
    }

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
            val zipSha = root["zip"]?.jsonObject?.get("sha256")?.jsonPrimitive
                ?.takeIf { it.isString }?.content
            if (zipSha != null) require(SHA.matches(zipSha)) { "bad zip sha256" }
            val out = ArrayList<SkillFile>(arr.size)
            val seen = HashSet<String>()
            var total = 0L
            for (el in arr) {
                val o = el.jsonObject
                val path = o["path"]?.jsonPrimitive?.takeIf { it.isString }?.content
                    ?: throw IllegalArgumentException("manifest file has no path")
                val sha = o["sha256"]?.jsonPrimitive?.takeIf { it.isString }?.content
                    ?: throw IllegalArgumentException("manifest file has no sha256: $path")
                // A quoted number is text, not a byte count.
                val count = o["bytes"]?.jsonPrimitive?.takeIf { !it.isString }?.content?.toLongOrNull()
                    ?: throw IllegalArgumentException("manifest file has no byte count: $path")
                require(SHA.matches(sha)) { "bad sha256 for $path" }
                require(count in 0..MAX_FILE_BYTES) { "bad byte count for $path" }
                require(isSafePath(path)) { "unsafe path in the manifest: $path" }
                require(seen.add(path)) { "duplicate path in the manifest: $path" }
                total += count
                require(total <= MAX_TOTAL_BYTES) { "manifest lists more than $MAX_TOTAL_BYTES bytes" }
                out += SkillFile(path, count, sha)
            }
            return SkillManifest(out, zipSha)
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
 *
 * The zip central directory is read first. A Unix symlink entry is rejected before any file is
 * read, because unpacking must never create a link. Zip64 and multi-disk archives are refused.
 */
object SkillManifestVerifier {
    const val MAX_ENTRIES = 2048

    private const val EOCD = 0x06054b50L
    private const val CENTRAL = 0x02014b50L
    private const val UNIX_HOST = 3
    private const val S_IFMT = 0xF000
    private const val S_IFLNK = 0xA000

    /** Throws [IllegalArgumentException] if the bundle does not match [manifest]. */
    fun verify(bundle: ByteArray, manifest: SkillManifest) {
        val centralEntries = rejectSymlinks(bundle)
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
                val digest = digestEntry(zin, want.bytes, name)
                total += want.bytes
                require(total <= SkillManifest.MAX_TOTAL_BYTES) { "bundle is larger than the manifest allows" }
                require(digest == want.sha256) { "sha256 mismatch for $name" }
            }
        }
        require(entries == centralEntries) { "bundle directory does not match its entries" }
        val missing = expected.keys - seen
        require(missing.isEmpty()) { "bundle is missing: ${missing.joinToString()}" }
    }

    /**
     * Reads the central directory and rejects every Unix symlink entry. Returns the directory's
     * entry count so the caller can prove that the local headers match it.
     */
    private fun rejectSymlinks(bundle: ByteArray): Int {
        require(bundle.size >= 22) { "bundle is not a zip" }
        var eocd = -1
        val stop = maxOf(0, bundle.size - 22 - 0xFFFF)
        var at = bundle.size - 22
        while (at >= stop) {
            if (u32(bundle, at) == EOCD) {
                eocd = at
                break
            }
            at--
        }
        require(eocd >= 0) { "bundle is not a zip" }
        require(u16(bundle, eocd + 4) == 0 && u16(bundle, eocd + 6) == 0) {
            "multi-disk bundle is not supported"
        }
        val entries = u16(bundle, eocd + 10)
        val cdSize = u32(bundle, eocd + 12)
        val cdOffset = u32(bundle, eocd + 16)
        require(entries != 0xFFFF && cdSize != 0xFFFFFFFFL && cdOffset != 0xFFFFFFFFL) {
            "zip64 bundle is not supported"
        }
        require(entries <= MAX_ENTRIES) { "bundle has too many entries" }
        require(cdOffset + cdSize <= bundle.size) { "broken central directory" }

        var pos = cdOffset.toInt()
        repeat(entries) {
            require(pos + 46 <= bundle.size && u32(bundle, pos) == CENTRAL) { "broken central directory" }
            val madeBy = u16(bundle, pos + 4)
            val nameLen = u16(bundle, pos + 28)
            val extraLen = u16(bundle, pos + 30)
            val commentLen = u16(bundle, pos + 32)
            val attrs = u32(bundle, pos + 38).toInt()
            val end = pos + 46 + nameLen + extraLen + commentLen
            require(end <= bundle.size) { "broken central directory" }
            if ((madeBy ushr 8) == UNIX_HOST && ((attrs ushr 16) and S_IFMT) == S_IFLNK) {
                throw IllegalArgumentException("symlink in the bundle: ${bundle.decodeToString(pos + 46, pos + 46 + nameLen)}")
            }
            pos = end
        }
        return entries
    }

    /** Hashes the current entry in small chunks. The decompressed bytes are never kept. */
    private fun digestEntry(zin: ZipInputStream, expected: Long, name: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(8192)
        var n = 0L
        while (true) {
            val r = zin.read(buf)
            if (r < 0) break
            n += r
            require(n <= expected) { "size mismatch for $name" }
            digest.update(buf, 0, r)
        }
        require(n == expected) { "size mismatch for $name" }
        return hex(digest.digest())
    }

    private fun hex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = digits[v ushr 4]
            out[i * 2 + 1] = digits[v and 0xF]
        }
        return String(out)
    }

    private fun u16(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    private fun u32(bytes: ByteArray, at: Int): Long =
        u16(bytes, at).toLong() or (u16(bytes, at + 2).toLong() shl 16)
}
