package dev.lattice.edge.download

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.decision.DecisionModels
import dev.lattice.edge.engine.GemmaEngine
import dev.lattice.edge.engine.GgufEngine
import dev.lattice.edge.engine.LiteRtModels
import dev.lattice.edge.tts.NeuralTtsModel
import dev.lattice.edge.tts.NeuralTtsModels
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
    /** Called after a neural voice bundle is in models/tts/ (#125), so the voice status updates. */
    private val onNeuralVoiceImported: () -> Unit = {},
    /** Called after the decision model file is added or replaced, so the loaded engine is dropped. */
    private val onDecisionModelImported: () -> Unit = {},
) {
    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status.asStateFlow()

    /**
     * Imports any .litertlm file as models/<sanitized name> and makes it the active LiteRT-LM model
     * (#113). Other .litertlm files stay on disk; one with the same name is replaced. A neural voice
     * bundle (#125: Kokoro or Phonon, by its published file name) goes to models/tts/ instead and
     * leaves the chat model alone.
     */
    private data class CopiedArtifact(val bytes: Long, val sha256: String, val headerSample: ByteArray)

    fun import(uri: Uri) {
        scope.launch(Dispatchers.IO) {
            val displayName = resolveDisplayName(uri)
            NeuralTtsModels.bundleFor(displayName)?.let { importNeuralVoice(uri, it); return@launch }
            if (DecisionModels.isDecisionBundle(displayName)) { importDecisionModel(uri); return@launch }
            // Some providers give no display name or one without .litertlm; the header check below
            // still rejects a file that is not a .litertlm model.
            val name = LiteRtModels.sanitizeName(displayName) ?: FALLBACK_LITERTLM_NAME
            val target = File(ctx.filesDir, "models/$name")
            target.parentFile?.mkdirs()
            val part = File(target.parentFile, "$name.import")
            try {
                _status.value = "Importing…"
                val copied = copyUriToFile(uri, part)
                // A renamed copy of the decision model has no telltale name; its size gives it away.
                if (DecisionModels.isDecisionBundle(null, copied.bytes)) {
                    error("that file is the EmbeddingGemma bundle for the Decision card, not a chat model. Import it there")
                }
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

    /**
     * Copies a neural voice bundle to models/tts/ under its published name (#125), replacing one
     * with the same name. The speech engine sees the new file on its next use; the voice status is
     * refreshed afterwards, whether or not the import worked.
     */
    private fun importNeuralVoice(uri: Uri, model: NeuralTtsModel) {
        val target = File(NeuralTtsModels.dir(File(ctx.filesDir, "models")), model.fileName)
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, "${model.fileName}.import")
        try {
            _status.value = "Importing ${model.label} voice…"
            copyUriToFile(uri, part)
            NeuralTtsModels.validate(part)?.let { error(it) }
            if (target.exists()) target.delete()
            check(part.renameTo(target)) { "Could not move voice model into place" }
            _status.value = "Imported ${model.label} voice, ${target.length() / 1_000_000} MB. It speaks when Neural is chosen under Voice (the default)."
        } catch (e: Exception) {
            part.delete()
            _status.value = "Import failed: ${e.message}"
        }
        onNeuralVoiceImported()
    }

    /**
     * Copies the decision model (EmbeddingGemma 2 740M, by its published file name) to models/decision/,
     * replacing the old file. It never becomes the chat model. Only the size and first byte are checked, so
     * a build you trust that is not the published one can still be imported.
     */
    private fun importDecisionModel(uri: Uri) {
        val target = File(DecisionModels.dir(File(ctx.filesDir, "models")), DecisionModels.FILE_NAME)
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, "${DecisionModels.FILE_NAME}.import")
        try {
            _status.value = "Importing the decision model…"
            copyUriToFile(uri, part)
            DecisionModels.validate(part)?.let { error(it) }
            if (target.exists()) target.delete()
            check(part.renameTo(target)) { "Could not move the decision model into place" }
            _status.value = "Imported the decision model, ${target.length() / 1_000_000} MB. Agents reach it with the decide tool."
        } catch (e: Exception) {
            part.delete()
            _status.value = "Import failed for the decision model: ${e.message}"
        }
        onDecisionModelImported()
    }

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
