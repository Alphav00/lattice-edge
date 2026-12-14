package dev.lattice.edge.horus

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** The result of one trip through the install gate. */
enum class InstallVerdict(val wire: String) {
    PASS("pass"),
    FAIL("fail"),
}

/**
 * One attempt of the Horus install gate, stored as an `InstallTrace/v1` JSON record.
 *
 * [open] writes and fsyncs the record before the gate writes any bundle bytes. If the process
 * halts after that point, the record stays on disk with `state: "open"`, which is the evidence of
 * the attempt. [close] rewrites the same file with the verdict and the failing stage. A trace is
 * never deleted, so a halted attempt stays visible after the next install.
 *
 * Records live in `<root>/traces/trace-<started_at>-<bundle_sha12>[-n].json`.
 */
class InstallTrace internal constructor(
    internal val file: File,
    private val skill: String,
    private val version: String,
    private val manifestSha256: String,
    private val bundleSha256: String,
    private val startedAt: Long,
) {
    /** Rewrites the record with the verdict. A second call replaces the first. */
    @Synchronized
    fun close(verdict: InstallVerdict, stage: String? = null, detail: String? = null) {
        val record = buildJsonObject {
            put("format", FORMAT)
            put("state", "closed")
            put("skill", skill)
            put("version", version)
            put("manifest_sha256", manifestSha256)
            put("bundle_sha256", bundleSha256)
            put("started_at", startedAt)
            put("finished_at", System.currentTimeMillis())
            put("verdict", verdict.wire)
            if (verdict == InstallVerdict.FAIL) {
                stage?.let { put("stage", it) }
                detail?.let { put("detail", it.take(MAX_DETAIL)) }
            }
        }
        writeAtomic(file, json.encodeToString(JsonObject.serializer(), record).encodeToByteArray())
    }

    private fun writeOpen() {
        val record = buildJsonObject {
            put("format", FORMAT)
            put("state", "open")
            put("skill", skill)
            put("version", version)
            put("manifest_sha256", manifestSha256)
            put("bundle_sha256", bundleSha256)
            put("started_at", startedAt)
        }
        writeAtomic(file, json.encodeToString(JsonObject.serializer(), record).encodeToByteArray())
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + ".part")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            val from = tmp.toPath()
            val to = target.toPath()
            try {
                Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(from, to, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    companion object {
        const val FORMAT = "InstallTrace/v1"
        const val DIR = "traces"

        private const val MAX_DETAIL = 500
        private val SHA = Regex("^[0-9a-f]{64}$")
        private val json = Json { prettyPrint = true }

        /**
         * Creates the trace directory and writes the open record. Call this before the first bundle
         * byte is written. [now] is the start time in epoch milliseconds.
         */
        fun open(
            root: File,
            skill: String,
            version: String,
            manifestSha256: String,
            bundleSha256: String,
            now: Long = System.currentTimeMillis(),
        ): InstallTrace {
            require(skill.isNotBlank() && version.isNotBlank()) { "trace needs a skill and a version" }
            require(SHA.matches(manifestSha256) && SHA.matches(bundleSha256)) {
                "trace needs both sha256 values"
            }
            val dir = File(root, DIR).apply { mkdirs() }
            require(dir.isDirectory) { "could not make the trace directory" }
            val trace = InstallTrace(
                file = newFile(dir, now, bundleSha256),
                skill = skill,
                version = version,
                manifestSha256 = manifestSha256,
                bundleSha256 = bundleSha256,
                startedAt = now,
            )
            trace.writeOpen()
            return trace
        }

        private fun newFile(dir: File, now: Long, bundleSha: String): File {
            val stem = "trace-$now-${bundleSha.take(12)}"
            var file = File(dir, "$stem.json")
            var n = 2
            while (file.exists()) file = File(dir, "$stem-${n++}.json")
            return file
        }
    }
}
