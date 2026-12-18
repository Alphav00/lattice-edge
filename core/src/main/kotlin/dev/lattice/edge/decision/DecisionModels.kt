package dev.lattice.edge.decision

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * The on-device decision model: EmbeddingGemma 2 740M as a LiteRT-LM bundle for the MediaPipe Decision
 * Maker. It lives in models/decision/ so it never becomes the chat model, and is found by its published
 * file name. The download is pinned to the published size and SHA-256 (Hugging Face, Apache-2.0, not gated).
 */
object DecisionModels {
    /** Subfolder of the app's models/ folder that holds the decision model. */
    const val DIR = "decision"

    const val FILE_NAME = "embeddinggemma-2-740m.litertlm"

    const val URL =
        "https://huggingface.co/litert-community/embeddinggemma-2-740m-litert-lm/resolve/main/$FILE_NAME"

    /** Published size of [FILE_NAME]. */
    const val BYTES = 484_622_336L

    /** Published SHA-256 of [FILE_NAME]. */
    const val SHA256 = "e7a8a2204b91e0f96e92960e84a09a89212e1633dcb7575a9bf3378b4df77f4c"

    /** Smaller files are truncated downloads or not models at all (the 270M text model is 165 MB). */
    const val MIN_BYTES = 100_000_000L

    fun dir(modelsDir: File): File = File(modelsDir, DIR)

    /**
     * True for anything that looks like an EmbeddingGemma bundle: a file name that contains
     * "embeddinggemma" (case, dashes, underscores and spaces ignored, any path dropped) or, when [length]
     * is given, a file of exactly the published size. The published name, a browser copy such as
     * "embeddinggemma-2-740m (1).litertlm", a prefixed copy such as "Copy of embeddinggemma-2-740m.litertlm" or
     * "google_embeddinggemma-2-740m.litertlm", the 270M file and sibling builds all match, so none of them can be taken
     * for a chat model (#266). A renamed file is caught by its size.
     */
    fun isDecisionBundle(fileName: String?, length: Long = -1L): Boolean {
        if (length == BYTES) return true
        val key = fileName?.trim()?.substringAfterLast('/')?.lowercase()?.replace(Regex("[^a-z0-9]"), "") ?: return false
        return "embeddinggemma" in key
    }

    /** Where a picked file goes, decided from its name and the size the picker reports, before any copy (#266). */
    sealed interface ImportRoute {
        data object Decision : ImportRoute
        data object Chat : ImportRoute
        data class Refuse(val message: String) : ImportRoute
    }

    /**
     * Route for a file picked on the LiteRT-LM (chat) card. A file of the published size goes to the
     * decision slot whatever its name; an EmbeddingGemma name of another known size is refused before the
     * copy (the 270M file, a sibling build); anything else is a chat model candidate. [declaredBytes] is the
     * picker's OpenableColumns.SIZE, null when it gives none.
     */
    fun route(displayName: String?, declaredBytes: Long?): ImportRoute = when {
        declaredBytes == BYTES -> ImportRoute.Decision
        !isDecisionBundle(displayName) -> ImportRoute.Chat
        declaredBytes != null && declaredBytes > 0 -> ImportRoute.Refuse(notPublished(declaredBytes))
        else -> ImportRoute.Decision
    }

    /**
     * Route for a file picked on the Decision card: always the decision slot, but a file whose known size
     * is not the published one is refused before 485 MB are copied. The header and size checks in
     * [validate] still run after the copy when the picker gives no size.
     */
    fun routeForDecisionCard(declaredBytes: Long?): ImportRoute =
        if (declaredBytes != null && declaredBytes > 0 && declaredBytes != BYTES) ImportRoute.Refuse(notPublished(declaredBytes))
        else ImportRoute.Decision

    /** The refusal for a file of [length] bytes that is not the published build. */
    fun notPublished(length: Long): String =
        "Not the published decision model ($length bytes; $FILE_NAME is $BYTES bytes)"

    /** The installed model file, or null when none is on the phone. */
    fun installed(modelsDir: File): File? =
        File(dir(modelsDir), FILE_NAME).takeIf { it.isFile && it.length() >= MIN_BYTES }

    /**
     * Why a file cannot be the decision model, or null when it may be. Only the size and the first
     * byte are checked (an HTML or JSON error page is rejected); the engine checks the rest.
     */
    fun invalidReason(length: Long, first: Int): String? = when {
        length < MIN_BYTES -> "Model file is empty or truncated ($length bytes)"
        first == '<'.code || first == '{'.code -> "File is not a decision model (looks like HTML or JSON)"
        else -> null
    }

    /**
     * The first bytes of every LiteRT-LM bundle, the published decision model included (checked
     * 2026-12-17 with a ranged read of [URL]: "LITERTLM" then a version word).
     */
    private val LITERTLM_MAGIC = "LITERTLM".toByteArray(Charsets.US_ASCII)

    /**
     * Why a file with this [header] is not a LiteRT-LM bundle, or null when it is (#266). A .gguf, .tflite,
     * PDF or other file given an "embeddinggemma" name passes the size check but fails here, so an import
     * can never replace a working decision model with it.
     */
    fun headerReason(header: ByteArray): String? =
        if (header.size >= LITERTLM_MAGIC.size && header.copyOf(LITERTLM_MAGIC.size).contentEquals(LITERTLM_MAGIC)) null
        else "File is not a LiteRT-LM model (.litertlm header missing)"

    /**
     * Why [file] cannot be installed as the decision model, or null when it can. Besides [invalidReason]
     * and the LITERTLM header, the size must be the published one (#266): the engine is pinned to that
     * build, and a sibling build or the 270M file would load and then give wrong scores.
     */
    fun validate(file: File): String? {
        if (!file.isFile) return "Model file not found"
        val header = runCatching {
            FileInputStream(file).use { input ->
                val buf = ByteArray(LITERTLM_MAGIC.size)
                var n = 0
                while (n < buf.size) {
                    val r = input.read(buf, n, buf.size - n)
                    if (r < 0) break
                    n += r
                }
                buf.copyOf(n)
            }
        }.getOrElse { return "Cannot read model file" }
        val first = header.firstOrNull()?.toInt()?.and(0xFF) ?: -1
        return invalidReason(file.length(), first) ?: headerReason(header)
            ?: notPublished(file.length()).takeIf { file.length() != BYTES }
    }

    /** Lower-case hex SHA-256 of [file], read in blocks. */
    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Why a downloaded file is not the pinned build, or null when its size and SHA-256 match. */
    fun checksumProblem(file: File): String? = when {
        file.length() != BYTES ->
            "Downloaded ${file.length()} bytes but the published file is $BYTES. Try again, or import the file."
        !sha256(file).equals(SHA256, ignoreCase = true) ->
            "The file does not match the published SHA-256. Try again, or import a file you trust."
        else -> null
    }
}
