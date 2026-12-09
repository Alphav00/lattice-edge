package dev.lattice.edge.download

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.engine.GemmaEngine
import dev.lattice.edge.engine.GgufEngine
import dev.lattice.edge.engine.LiteRtModels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Copies user-picked .litertlm or .gguf files (Storage Access Framework) into app-specific storage. */
class ModelImporter(
    private val ctx: Context,
    private val gemma: GemmaEngine,
    private val gguf: GgufEngine,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) {
    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status.asStateFlow()

    /**
     * Imports any .litertlm file as models/<sanitized name> and makes it the active LiteRT-LM model
     * (#113). Other .litertlm files stay on disk; one with the same name is replaced.
     */
    private data class CopiedArtifact(val bytes: Long, val sha256: String, val headerSample: ByteArray)

    fun import(uri: Uri) {
        scope.launch(Dispatchers.IO) {
            // Some providers give no display name or one without .litertlm; the header check below
            // still rejects a file that is not a .litertlm model.
            val name = LiteRtModels.sanitizeName(resolveDisplayName(uri)) ?: FALLBACK_LITERTLM_NAME
            val target = File(ctx.filesDir, "models/$name")
            target.parentFile?.mkdirs()
            val part = File(target.parentFile, "$name.import")
            try {
                _status.value = "Importing…"
                val copied = copyUriToFile(uri, part)
                GemmaEngine.validateModelFile(part)?.let { error(it) }
                val allowlist = loadAllowlist()
                val verificationBadge = when (
                    val outcome = ModelArtifactVerifier.verifyOrMarkUnverified(
                        allowlist = allowlist,
                        actualSize = copied.bytes,
                        actualSha256 = copied.sha256,
                        headerSample = copied.headerSample,
                    )
                ) {
                    is ModelArtifactVerifier.VerifyOutcome.Failed -> error(outcome.userMessage)
                    is ModelArtifactVerifier.VerifyOutcome.Verified -> "Verified (sha256: ${copied.sha256.take(12)}…)"
                    is ModelArtifactVerifier.VerifyOutcome.Unverified -> "unverified (sha256: ${copied.sha256.take(12)}…)"
                }
                gemma.release()
                if (target.exists()) target.delete()
                check(part.renameTo(target)) { "Could not move model into place" }
                settings.setLitertlmModelPath(target.absolutePath)
                _status.value = "Imported $name, ${target.length() / 1_000_000} MB · $verificationBadge"
            } catch (e: Exception) {
                part.delete()
                _status.value = "Import failed: ${e.message}"
            }
        }
    }

    fun importGguf(uri: Uri) {
        scope.launch(Dispatchers.IO) {
            val name = resolveDisplayName(uri)
                ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
                ?.takeIf { it.endsWith(".gguf", ignoreCase = true) }
                ?: "model.gguf"
            val target = File(ctx.filesDir, "models/$name")
            target.parentFile?.mkdirs()
            val part = File(target.parentFile, "$name.import")
            try {
                _status.value = "Importing GGUF…"
                val copied = copyUriToFile(uri, part)
                GgufEngine.validateModelFile(part)?.let { error(it) }
                val allowlist = loadAllowlist()
                val verificationBadge = when (
                    val outcome = ModelArtifactVerifier.verifyOrMarkUnverified(
                        allowlist = allowlist,
                        actualSize = copied.bytes,
                        actualSha256 = copied.sha256,
                        headerSample = copied.headerSample,
                    )
                ) {
                    is ModelArtifactVerifier.VerifyOutcome.Failed -> error(outcome.userMessage)
                    is ModelArtifactVerifier.VerifyOutcome.Verified -> "Verified (sha256: ${copied.sha256.take(12)}…)"
                    is ModelArtifactVerifier.VerifyOutcome.Unverified -> "unverified (sha256: ${copied.sha256.take(12)}…)"
                }
                gguf.release()
                if (target.exists()) target.delete()
                check(part.renameTo(target)) { "Could not move GGUF model into place" }
                settings.setGgufModelPath(target.absolutePath)
                _status.value = "Imported GGUF ${target.length() / 1_000_000} MB · $verificationBadge"
            } catch (e: Exception) {
                part.delete()
                _status.value = "GGUF import failed: ${e.message}"
            }
        }
    }

    private fun loadAllowlist(): ModelAllowlist = runCatching {
        val raw = ctx.assets.open("model_allowlists/1_0_3.json").bufferedReader().use { it.readText() }
        ModelAllowlist.parse(raw)
    }.getOrElse { ModelAllowlist() }

    private fun copyUriToFile(uri: Uri, part: File): CopiedArtifact {
        val input = ctx.contentResolver.openInputStream(uri) ?: error("Cannot open file")
        val digest = MessageDigest.getInstance("SHA-256")
        var headerSample = ByteArray(0)
        var done = 0L
        input.use { src ->
            FileOutputStream(part).use { out ->
                val buf = ByteArray(1 shl 16)
                var last = 0L
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    digest.update(buf, 0, n)
                    if (headerSample.size < 256) {
                        val take = minOf(n, 256 - headerSample.size)
                        headerSample += buf.copyOfRange(0, take)
                    }
                    done += n
                    if (done - last > 50_000_000) {
                        last = done
                        _status.value = "Imported ${done / 1_000_000} MB…"
                    }
                }
            }
        }
        return CopiedArtifact(
            bytes = done,
            sha256 = ModelArtifactVerifier.toHex(digest.digest()),
            headerSample = headerSample,
        )
    }

    private fun resolveDisplayName(uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private companion object {
        /** Import name when the picker gives no usable .litertlm display name. */
        const val FALLBACK_LITERTLM_NAME = "imported.litertlm"
    }
}
