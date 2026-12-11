package dev.lattice.edge.engine

import java.io.File

/**
 * Which .litertlm file the LiteRT-LM engine (EngineId.GEMMA) loads, and how imported or
 * downloaded files are named (#113). Pure file logic, so it is unit-tested on the JVM.
 */
object LiteRtModels {
    const val EXTENSION = ".litertlm"

    /** The fixed file name used before #113; still loaded when no other file is set. */
    const val LEGACY_NAME = "gemma.litertlm"

    /**
     * The file to load: [configuredPath] when it is set and exists, else the legacy
     * `models/gemma.litertlm` in [modelsDir] when present, else null (no model).
     */
    fun resolve(configuredPath: String, modelsDir: File): File? {
        val configured = configuredPath.trim()
        if (configured.isNotEmpty()) {
            val f = File(configured)
            // A voice or decision bundle saved as the chat model (before #263) is never loaded as one.
            if (f.isFile && !isNonChatBundle(f)) return f
        }
        return File(modelsDir, LEGACY_NAME).takeIf { it.isFile }
    }

    /**
     * True for a .litertlm file that is known not to be a chat model: an on-device voice bundle
     * (#125, Kokoro or Phonon by its published name) or an EmbeddingGemma decision bundle. Loading
     * one as the chat model fails late (`LlmMetadata not found`), after the working model was released (#263).
     */
    fun isNonChatBundle(file: File): Boolean =
        isVoiceBundleName(file.name) ||
            dev.lattice.edge.decision.DecisionModels.isDecisionBundle(file.name, file.length())

    /**
     * True when [name] is a voice bundle's published name or a copy of it, such as
     * "kokoro_int8_gpu_fp16 (1).litertlm" (case, separators and a copy suffix ignored; PR 264 m3).
     */
    fun isVoiceBundleName(name: String): Boolean {
        val key = nameKey(name)
        return key.isNotEmpty() && dev.lattice.edge.tts.NeuralTtsModel.entries.any { key.startsWith(nameKey(it.fileName)) }
    }

    /** Lower-case letters and digits of the file name without its extension. */
    private fun nameKey(name: String): String =
        name.trim().substringAfterLast('/').lowercase().removeSuffix(EXTENSION).replace(Regex("[^a-z0-9]"), "")

    /** Like [resolve], but never null: the legacy path stands in, so validation reports "not found". */
    fun resolveOrLegacy(configuredPath: String, modelsDir: File): File =
        resolve(configuredPath, modelsDir) ?: File(modelsDir, LEGACY_NAME)

    /**
     * LiteRT-LM native tool calling is only known to work with Gemma builds, so tool specs are
     * sent only when the file name starts with "gemma" (case-insensitive).
     */
    fun supportsTools(fileName: String?): Boolean =
        fileName != null && fileName.startsWith("gemma", ignoreCase = true)

    /**
     * A safe file name for models/: characters outside [A-Za-z0-9._-] become "_". Null when the
     * name does not end with .litertlm or has nothing before the extension.
     */
    fun sanitizeName(raw: String?): String? {
        val name = raw?.trim()?.substringAfterLast('/')?.replace(Regex("[^A-Za-z0-9._-]"), "_") ?: return null
        if (!name.endsWith(EXTENSION, ignoreCase = true)) return null
        val stem = name.dropLast(EXTENSION.length).trimStart('.')
        if (stem.isEmpty()) return null
        return stem + EXTENSION
    }

    /** The file name a download URL points at (last path segment, query and fragment dropped), sanitized. */
    fun nameFromUrl(url: String): String? {
        val path = url.substringBefore('#').substringBefore('?').trimEnd('/')
        val last = path.substringAfterLast('/')
        val decoded = runCatching { java.net.URLDecoder.decode(last, "UTF-8") }.getOrDefault(last)
        return sanitizeName(decoded)
    }

    /**
     * The .litertlm chat models in [modelsDir], by name. Partial downloads and imports are skipped,
     * and so are the voice and decision bundles ([isNonChatBundle]).
     */
    fun list(modelsDir: File): List<File> =
        modelsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(EXTENSION, ignoreCase = true) && !isNonChatBundle(it) }
            ?.sortedBy { it.name.lowercase() }
            .orEmpty()
}
