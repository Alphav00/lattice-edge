package dev.lattice.edge.agent

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.Reader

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

    /** Hard cap on raw PDF bytes read into memory before [PdfText.extract] (16 MB). */
    const val MAX_PDF_BYTES = 16 * 1024 * 1024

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
     * Reads a picked file as text. Plain text is stream-read as UTF-8 up to [MAX_TEXT_CHARS]. A PDF
     * is stream-read up to [MAX_PDF_BYTES] and decoded with [PdfText] (no new library): its
     * Flate-compressed content streams are inflated with the JDK and the text operators decoded.
     * A PDF with no text layer gives the "no text in this file" sentence instead of an empty string.
     */
    fun readPicked(context: Context, uri: Uri): ReadResult {
        val name = displayName(context, uri) ?: "picked file"
        val type = context.contentResolver.getType(uri).orEmpty()
        val lower = name.lowercase()
        if (type == "application/pdf" || lower.endsWith(".pdf")) {
            val bytes = try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    readBytesCapped(stream, MAX_PDF_BYTES)
                }
            } catch (e: Exception) {
                return ReadResult.Refused("The file could not be read.")
            } ?: return ReadResult.Refused("The file could not be opened.")
            if (bytes.isEmpty()) return ReadResult.Refused("This PDF is too large to read on the phone (over 16 MB).")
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
        val (text, truncated) = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                stream.bufferedReader().use { reader -> readTextCapped(reader, MAX_TEXT_CHARS) }
            }
        } catch (e: Exception) {
            return ReadResult.Refused("The file could not be read.")
        } ?: return ReadResult.Refused("The file could not be opened.")
        if (text.isBlank()) return ReadResult.Refused("The file is empty.")
        return ReadResult.Ok(PickedText(name, text, truncated))
    }

    /**
     * Reads at most [maxBytes] from [stream] without loading the whole file into heap.
     * Returns an empty [ByteArray] if the stream exceeds [maxBytes].
     */
    internal fun readBytesCapped(stream: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) return ByteArray(0)
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    /**
     * Reads at most [maxChars] from [reader] without loading the whole file into heap.
     * Returns the text paired with whether it was truncated.
     */
    internal fun readTextCapped(reader: Reader, maxChars: Int): Pair<String, Boolean> {
        val out = StringBuilder()
        val buffer = CharArray(8 * 1024)
        var truncated = false
        while (out.length < maxChars) {
            val remaining = maxChars - out.length
            val toRead = minOf(buffer.size, remaining)
            val read = reader.read(buffer, 0, toRead)
            if (read <= 0) break
            out.append(buffer, 0, read)
        }
        if (out.length == maxChars && reader.read() >= 0) {
            truncated = true
        }
        return out.toString() to truncated
    }

    private fun displayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (e: Exception) {
        null
    }
}
