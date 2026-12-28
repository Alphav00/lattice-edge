package dev.lattice.edge.agent

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/** The text of one picked file, with the name shown as its source. */
data class PickedText(val name: String, val text: String, val truncated: Boolean = false)

/** What reading a picked file gave back: its text, or one sentence the screen can show. */
sealed interface ReadResult {
    data class Ok(val picked: PickedText) : ReadResult
    data class Refused(val reason: String) : ReadResult
}

/**
 * The agent's files on the phone, in app storage only:
 *  - `agent-templates.json`, the template library, written whole on every change;
 *  - the text the user picks for one session, held in memory by the screen and never written.
 *
 * There is no database and no schema here, so the Room schema guard is untouched.
 */
object AgentFiles {
    const val TEMPLATE_FILE = "agent-templates.json"

    /** The largest picked file this build reads, in characters (about 2 MB of text). */
    const val MAX_TEXT_CHARS = 2_000_000

    /**
     * A template store on [file], seeded with [StarterTemplates] the first time it is read.
     *
     * The seed is written before the store is built, because the store reads the file once in its own
     * constructor: a seed written after it would leave the first session with an empty library and
     * every chain would refuse with "no template". After the first write the file is the truth, even
     * when the user emptied the library on purpose.
     */
    fun templates(file: File): TemplateStore {
        if (!file.isFile) {
            file.parentFile?.mkdirs()
            val seed = JsonTemplateStore(read = { null }, write = { text -> file.writeText(text) })
            StarterTemplates.all.forEach { seed.put(it) }
        }
        return JsonTemplateStore(
            read = { if (file.isFile) file.readText() else null },
            write = { text -> file.parentFile?.mkdirs(); file.writeText(text) },
        )
    }

    /** The store in this app's own files folder. */
    fun templates(context: Context): TemplateStore = templates(File(context.filesDir, TEMPLATE_FILE))

    /**
     * Reads a picked file as text. Plain text is read as UTF-8 up to [MAX_TEXT_CHARS]. A PDF is read
     * with [PdfText] (no new library): its Flate-compressed content streams are inflated with the JDK
     * and the text operators decoded. A PDF with no text layer gives the "no text in this file"
     * sentence instead of an empty string.
     */
    fun readPicked(context: Context, uri: Uri): ReadResult {
        val name = displayName(context, uri) ?: "picked file"
        val type = context.contentResolver.getType(uri).orEmpty()
        val lower = name.lowercase()
        if (type == "application/pdf" || lower.endsWith(".pdf")) {
            val bytes = try {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            } catch (e: Exception) {
                return ReadResult.Refused("The file could not be read.")
            }
            if (bytes == null) return ReadResult.Refused("The file could not be opened.")
            return when (val read = PdfText.extract(bytes)) {
                is PdfTextResult.Text -> {
                    val truncated = read.text.length > MAX_TEXT_CHARS
                    val cut = if (truncated) read.text.substring(0, MAX_TEXT_CHARS) else read.text
                    ReadResult.Ok(PickedText(name, cut, truncated))
                }
                is PdfTextResult.NoText -> ReadResult.Refused(read.reason)
            }
        }
        val isText = type.startsWith("text/") || lower.endsWith(".txt") || lower.endsWith(".md") || type == "application/json"
        if (!isText) {
            return ReadResult.Refused("This file cannot be read on the phone. Pick a text file (.txt or .md).")
        }
        val text = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                stream.bufferedReader().use { reader -> reader.readText() }
            }
        } catch (e: Exception) {
            return ReadResult.Refused("The file could not be read.")
        } ?: return ReadResult.Refused("The file could not be opened.")
        if (text.isBlank()) return ReadResult.Refused("The file is empty.")
        val truncated = text.length > MAX_TEXT_CHARS
        val cut = if (truncated) text.substring(0, MAX_TEXT_CHARS) else text
        return ReadResult.Ok(PickedText(name, cut, truncated))
    }

    private fun displayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (e: Exception) {
        null
    }
}