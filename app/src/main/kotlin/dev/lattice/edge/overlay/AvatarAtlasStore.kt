package dev.lattice.edge.overlay

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.lattice.edge.avatar.AtlasGrid
import java.io.File

/**
 * Optional sprite atlas for the avatar, imported by the user on the phone. Nothing is bundled in the
 * APK: without an import the overlay draws its built-in orb. The file must be a PNG with the
 * [AtlasGrid] layout (1152 x 2304, eight pose rows of 192 x 288 cells).
 */
class AvatarAtlasStore(private val ctx: Context) {
    private val file: File get() = File(ctx.filesDir, "avatar/atlas.png")

    val hasAtlas: Boolean get() = file.isFile

    /** Decodes the imported atlas, or null when there is none or it no longer fits the grid. */
    fun load(): ImageBitmap? {
        val f = file.takeIf { it.isFile } ?: return null
        // Bounds first: never fully decode a file whose dimensions are wrong.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(f.path, bounds) }
        if (!AtlasGrid.accepts(bounds.outWidth, bounds.outHeight)) return null
        val bmp = runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull() ?: return null
        if (!AtlasGrid.accepts(bmp.width, bmp.height)) { bmp.recycle(); return null }
        return bmp.asImageBitmap()
    }

    /** Copies [uri] in after checking size and dimensions. Returns null on success, else why not. */
    fun import(uri: Uri): String? {
        val cr = ctx.contentResolver
        val size = runCatching {
            cr.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        }.getOrNull()
        if (size != null && size > AtlasGrid.MAX_BYTES) return "File is over 8 MB."
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } }
        if (opts.outMimeType != "image/png") return "Pick a PNG file."
        if (!AtlasGrid.accepts(opts.outWidth, opts.outHeight)) {
            return "Atlas must be ${AtlasGrid.WIDTH} x ${AtlasGrid.HEIGHT} px (got ${opts.outWidth} x ${opts.outHeight})."
        }
        val tmp = File(ctx.filesDir, "avatar/atlas.tmp")
        tmp.parentFile?.mkdirs()
        val copied = runCatching {
            cr.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { out -> input.copyTo(out, limit = AtlasGrid.MAX_BYTES) }
            } ?: return "Could not open the file."
        }
        if (copied.isFailure) { tmp.delete(); return copied.exceptionOrNull()?.message ?: "Copy failed." }
        // Keep the current atlas aside until the new one is in place; restore it on failure.
        val backup = File(ctx.filesDir, "avatar/atlas.bak")
        backup.delete()
        val hadOld = file.isFile && file.renameTo(backup)
        if (!tmp.renameTo(file)) {
            tmp.delete()
            if (hadOld) backup.renameTo(file)
            return "Could not save the atlas."
        }
        backup.delete()
        return null
    }

    fun clear() { file.delete() }
}

private fun java.io.InputStream.copyTo(out: java.io.OutputStream, limit: Long): Long {
    val buf = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = read(buf)
        if (n < 0) return total
        total += n
        if (total > limit) throw IllegalStateException("File is over 8 MB.")
        out.write(buf, 0, n)
    }
}
