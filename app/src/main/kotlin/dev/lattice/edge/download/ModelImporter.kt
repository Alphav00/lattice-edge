package dev.lattice.edge.download

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.decision.DecisionModels
import dev.lattice.edge.engine.GemmaEngine
import dev.lattice.edge.engine.GgufEngine
import dev.lattice.edge.engine.GgufMetadata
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
    data class PendingGgufTrust(
        val fileName: String,
        val bytes: Long,
        val sha256: String,
        val targetPath: String,
        val partPath: String,
    )

    /** One import at a time, so the GGUF part-file sweep never deletes a file another import is copying. */
    private val gate = ImportGate()

    /**
     * A GGUF part file left by a killed import or an unanswered trust prompt (#288). Skipped when an import
     * has already started: that import's own sweep does the same job.
     */
    private val startupSweep = scope.launch(Dispatchers.IO) {
        gate.runIfIdle { cleanupStaleImports(File(ctx.filesDir, "models")) }
    }

    /** Runs an import on the IO dispatcher, or says another import is running instead of racing it. */
    private fun launchImport(block: suspend () -> Unit) {
        scope.launch(Dispatchers.IO) {
            // A pick during the start-up sweep waits for it rather than hearing "another import" (Gemini batch 2 F2).
            startupSweep.join()
            if (!gate.runIfIdle(block)) _status.value = ImportGate.BUSY
        }
    }

    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status.asStateFlow()

    private val _pendingGgufTrust = MutableStateFlow<PendingGgufTrust?>(null)
    val pendingGgufTrust: StateFlow<PendingGgufTrust?> = _pendingGgufTrust.asStateFlow()

    /**
     * Imports any .litertlm file as models/<sanitized name> and makes it the active LiteRT-LM model
     * (#113). Other .litertlm files stay on disk; one with the same name is replaced. A neural voice
     * bundle (#125: Kokoro or Phonon, by its published file name) goes to models/tts/ instead and
     * leaves the chat model alone.
     */
    private data class CopiedArtifact(val bytes: Long, val sha256: String, val headerSample: ByteArray)

    fun import(uri: Uri) {
        launchImport {
            val displayName = resolveDisplayName(uri)
            NeuralTtsModels.bundleFor(displayName)?.let { importNeuralVoice(uri, it); return@launchImport }
            if (DecisionModels.isDecisionBundle(displayName)) { importDecisionModel(uri); return@launchImport }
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
                if (LiteRtModels.isNonChatBundle(part)) {
                    error("that file is a voice or decision bundle, not a chat model")
                }
                GemmaEngine.validateModelFile(part)?.let { error(it) }
                val verificationBadge = when (
                    val d = ModelVerificationDecision.forImport(
                        load = loadAllowlist(),
                        actualSize = copied.bytes,
                        actualSha256 = copied.sha256,
                        headerSample = copied.headerSample,
                    )
                ) {
                    is ModelVerificationDecision.Decision.Reject -> error(d.userMessage)
                    is ModelVerificationDecision.Decision.AcceptPinned -> ModelVerificationDecision.label(true, d.sha256)
                    is ModelVerificationDecision.Decision.AcceptUnpinned -> ModelVerificationDecision.label(false, d.sha256)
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

    fun importGguf(uri: Uri, trustUnpinned: Boolean = false) {
        launchImport {
            val modelsDir = File(ctx.filesDir, "models")
            modelsDir.mkdirs()
            cleanupStaleImports(modelsDir)
            _pendingGgufTrust.value = null
            val name = resolveDisplayName(uri)
                ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
                ?.takeIf { it.endsWith(".gguf", ignoreCase = true) }
                ?: "model.gguf"
            val target = File(modelsDir, name)
            val part = File(modelsDir, "$name.import")
            var keepPartForTrust = false
            try {
                val declaredBytes = resolveDisplaySize(uri)
                if (declaredBytes != null && declaredBytes > MAX_GGUF_BYTES) {
                    error("GGUF exceeds ${MAX_GGUF_BYTES / (1024L * 1024 * 1024)} GB import limit")
                }
                checkFreeSpace(modelsDir, declaredBytes ?: 0L)
                _status.value = "Importing GGUF…"
                val copied = copyUriToFile(uri, part, maxBytes = MAX_GGUF_BYTES)
                GgufEngine.validateModelFile(part)?.let { error(it) }
                GgufMetadata.validateStructure(part)?.let { error(it) }
                when (
                    val d = ModelVerificationDecision.forImport(
                        load = loadAllowlist(),
                        actualSize = copied.bytes,
                        actualSha256 = copied.sha256,
                        headerSample = copied.headerSample,
                    )
                ) {
                    is ModelVerificationDecision.Decision.Reject -> error(d.userMessage)
                    is ModelVerificationDecision.Decision.AcceptPinned -> {
                        val badge = ModelVerificationDecision.label(true, d.sha256)
                        activateGgufImport(part, target, badge)
                    }
                    is ModelVerificationDecision.Decision.AcceptUnpinned -> {
                        if (trustUnpinned) {
                            val badge = ModelVerificationDecision.label(false, d.sha256)
                            activateGgufImport(part, target, badge)
                        } else {
                            keepPartForTrust = true
                            _pendingGgufTrust.value = PendingGgufTrust(
                                fileName = name,
                                bytes = copied.bytes,
                                sha256 = d.sha256,
                                targetPath = target.absolutePath,
                                partPath = part.absolutePath,
                            )
                            _status.value = "GGUF awaiting trust confirmation (${d.sha256.take(12)})"
                        }
                    }
                }
            } catch (e: Exception) {
                if (!keepPartForTrust) part.delete()
                _status.value = "GGUF import failed: ${e.message}"
            }
        }
    }

    fun confirmPendingGgufImport() {
        val pending = _pendingGgufTrust.value ?: return
        // While another import runs, the prompt stays up so it can be confirmed afterwards.
        launchImport {
            // A newer GGUF import replaced this prompt (and swept its part file) before the gate opened.
            if (_pendingGgufTrust.value != pending) return@launchImport
            _pendingGgufTrust.value = null
            val part = File(pending.partPath)
            val target = File(pending.targetPath)
            try {
                if (!part.isFile) error("Staged GGUF file is missing")
                val badge = ModelVerificationDecision.label(false, pending.sha256)
                activateGgufImport(part, target, badge)
            } catch (e: Exception) {
                part.delete()
                _status.value = "GGUF import failed: ${e.message}"
            }
        }
    }

    fun cancelPendingGgufImport() {
        val pending = _pendingGgufTrust.value ?: return
        _pendingGgufTrust.value = null
        scope.launch(Dispatchers.IO) {
            // While another import runs it may be copying into the same part path, so leave the file:
            // that import's sweep, or the next start-up sweep, removes a stale one.
            // Inside the gate only: a new import may have started (its status must stand) or staged a new
            // prompt on the same part path (its file must stay) before this ran (Gemini batch 2 F1).
            gate.runIfIdle {
                if (_pendingGgufTrust.value?.partPath != pending.partPath) File(pending.partPath).delete()
                if (_pendingGgufTrust.value == null) _status.value = "GGUF import cancelled"
            }
        }
    }

    private suspend fun activateGgufImport(part: File, target: File, verificationBadge: String) {
        gguf.release()
        if (target.exists()) target.delete()
        check(part.renameTo(target)) { "Could not move GGUF model into place" }
        settings.setGgufModelPath(target.absolutePath)
        _status.value = "Imported GGUF ${target.length() / 1_000_000} MB · $verificationBadge"
    }

    private fun cleanupStaleImports(modelsDir: File) {
        modelsDir.listFiles()?.forEach { f ->
            // Only GGUF part files: a .litertlm, voice or decision import may still be copying.
            if (f.isFile && f.name.endsWith(".gguf.import", ignoreCase = true)) {
                runCatching { f.delete() }
            }
        }
    }

    private fun checkFreeSpace(dir: File, requiredBytes: Long) {
        val avail = runCatching { StatFs(dir.absolutePath).availableBytes }.getOrNull() ?: return
        val needed = requiredBytes.coerceAtLeast(0L) + FREE_SPACE_HEADROOM_BYTES
        if (avail < needed) {
            error("Not enough free space (${avail / 1_000_000} MB free, need ${needed / 1_000_000} MB)")
        }
    }

    private fun loadAllowlist(): AllowlistLoad = AllowlistLoad.from {
        ctx.assets.open(ModelAllowlistAsset.PATH).bufferedReader().use { it.readText() }
    }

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
     * replacing the old file. It never becomes the chat model. Only the size and the LITERTLM header are
     * checked, so a build you trust that is not the published one can still be imported.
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

    private fun copyUriToFile(uri: Uri, part: File, maxBytes: Long = Long.MAX_VALUE): CopiedArtifact {
        val input = ctx.contentResolver.openInputStream(uri) ?: error("Cannot open file")
        val hasher = StreamingArtifactHasher()
        var done = 0L
        input.use { src ->
            FileOutputStream(part).use { out ->
                val buf = ByteArray(1 shl 16)
                var last = 0L
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    done += n
                    if (done > maxBytes) {
                        error("File exceeds ${maxBytes / (1024L * 1024 * 1024)} GB import limit")
                    }
                    out.write(buf, 0, n)
                    hasher.update(buf, 0, n)
                    if (done - last > 50_000_000) {
                        last = done
                        _status.value = "Imported ${done / 1_000_000} MB…"
                    }
                }
            }
        }
        return CopiedArtifact(
            bytes = done,
            sha256 = hasher.sha256Hex(),
            headerSample = hasher.headerSample,
        )
    }

    private fun resolveDisplayName(uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun resolveDisplaySize(uri: Uri): Long? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0).takeIf { it > 0L } else null
        }
    }.getOrNull()

    private companion object {
        /** Import name when the picker gives no usable .litertlm display name. */
        const val FALLBACK_LITERTLM_NAME = "imported.litertlm"
        /** Hard cap for user-picked GGUF files (#288). */
        const val MAX_GGUF_BYTES = 16L * 1024 * 1024 * 1024
        /** Minimum free space headroom required alongside a GGUF import (#288). */
        const val FREE_SPACE_HEADROOM_BYTES = 512L * 1024 * 1024
    }
}
