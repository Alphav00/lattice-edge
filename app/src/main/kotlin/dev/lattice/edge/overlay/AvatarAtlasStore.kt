package dev.lattice.edge.overlay

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.lattice.edge.avatar.AtlasGrid
import dev.lattice.edge.avatar.AtlasLayout
import java.io.File

/** A decoded sheet and the layout that maps poses onto it. */
class AvatarSprite(val image: ImageBitmap, val layout: AtlasLayout)

/**
 * Optional sprite sheet for the avatar, imported by the user on the phone. Nothing is bundled in the
 * APK: without an import the overlay draws its built-in orb.
 *
 * The sheet is a PNG, JPEG or WebP. A 1152 x 2304 Candy Cockpit sheet works on its own
 * ([AtlasLayout.CANDY]); any other grid needs a layout file (docs/atlas/avatar-atlas.v1.schema.json),
 * imported separately, whose image size matches the sheet exactly.
 */
class AvatarAtlasStore(private val ctx: Context) {
    private val dir: File get() = File(ctx.filesDir, "avatar")
    private val file: File get() = File(dir, "atlas.png") // name kept from v1; the content may be any accepted format
    private val layoutFile: File get() = File(dir, "atlas.json")

    val hasAtlas: Boolean get() = file.isFile
    val hasLayout: Boolean get() = layoutFile.isFile

    /** The imported layout file, or null when there is none or it no longer parses. */
    private fun importedLayout(): AtlasLayout? {
        val f = layoutFile.takeIf { it.isFile && it.length() <= AtlasLayout.MAX_LAYOUT_BYTES } ?: return null
        val text = runCatching { f.readText() }.getOrNull() ?: return null
        return (AtlasLayout.parse(text) as? AtlasLayout.Parsed.Ok)?.layout
    }

    /** The layout for a sheet of [w] x [h]: the imported one if it fits, else the built-in Candy grid if that fits. */
    private fun layoutFor(w: Int, h: Int): AtlasLayout? =
        importedLayout()?.takeIf { it.accepts(w, h) } ?: AtlasLayout.CANDY.takeIf { it.accepts(w, h) }

    private fun bounds(): Pair<Int, Int>? {
        val f = file.takeIf { it.isFile } ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(f.path, o) }
        return if (o.outWidth > 0 && o.outHeight > 0) o.outWidth to o.outHeight else null
    }

    /** Decodes the sheet with its layout, or null when there is no sheet or no layout fits it. */
    fun load(): AvatarSprite? {
        // Bounds first: never fully decode a file whose size no layout describes.
        val (w, h) = bounds() ?: return null
        val layout = layoutFor(w, h) ?: return null
        if (w.toLong() * h > AtlasLayout.MAX_PIXELS) return null
        val bmp = runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull() ?: return null
        if (!layout.accepts(bmp.width, bmp.height)) { bmp.recycle(); return null }
        return AvatarSprite(bmp.asImageBitmap(), layout)
    }

    /** One line on what the overlay will show, for the Status screen. */
    fun describe(): String {
        val (w, h) = bounds() ?: return if (hasLayout) "Layout imported. Import its sheet too." else "Built-in avatar."
        val layout = layoutFor(w, h)
        return when {
            layout != null -> "Using \"${layout.name}\" ($w x $h)."
            hasLayout && importedLayout() == null -> "The layout file no longer reads. Import it again."
            hasLayout -> "The sheet is $w x $h, but the layout is for ${importedLayout()!!.width} x ${importedLayout()!!.height}."
            else -> "The sheet is $w x $h. Import its layout file (.json), or use a ${AtlasGrid.WIDTH} x ${AtlasGrid.HEIGHT} sheet."
        }
    }

    /** Copies the sheet at [uri] in after checking its type, file size and pixel count. Returns null on success, else why not. */
    fun import(uri: Uri): String? {
        val cr = ctx.contentResolver
        val size = sizeOf(uri)
        if (size != null && size > AtlasGrid.MAX_BYTES) return "File is over 8 MB."
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } }
        if (opts.outMimeType !in IMAGE_TYPES) return "Pick a PNG, JPEG or WebP file."
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return "Could not read the image."
        if (opts.outWidth.toLong() * opts.outHeight > AtlasLayout.MAX_PIXELS) {
            return "Sheet is ${opts.outWidth} x ${opts.outHeight}: at most ${AtlasLayout.MAX_PIXELS} pixels (for example 4096 x 2048)."
        }
        return replace(file, "atlas.tmp") { out ->
            cr.openInputStream(uri)?.use { input -> input.copyTo(out, limit = AtlasGrid.MAX_BYTES) } ?: error("Could not open the file.")
        }
    }

    /** Reads and checks the layout file at [uri], then stores it. Returns null on success, else why not. */
    fun importLayout(uri: Uri): String? {
        val size = sizeOf(uri)
        if (size != null && size > AtlasLayout.MAX_LAYOUT_BYTES) return "Layout file is over 64 KB."
        val text = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                val bytes = input.readNBytesCompat(AtlasLayout.MAX_LAYOUT_BYTES + 1)
                if (bytes.size > AtlasLayout.MAX_LAYOUT_BYTES) return "Layout file is over 64 KB."
                bytes.toString(Charsets.UTF_8)
            }
        }.getOrNull() ?: return "Could not open the file."
        when (val p = AtlasLayout.parse(text)) {
            is AtlasLayout.Parsed.Invalid -> return p.reason
            is AtlasLayout.Parsed.Ok -> Unit
        }
        return replace(layoutFile, "atlas.json.tmp") { out -> out.write(text.toByteArray(Charsets.UTF_8)) }
    }

    /** Removes the sheet and the layout file. */
    fun clear() { file.delete(); layoutFile.delete() }

    private fun sizeOf(uri: Uri): Long? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }.getOrNull()

    /** Writes [target] through a temp file; the old file is kept until the new one is in place. */
    private fun replace(target: File, tmpName: String, write: (java.io.OutputStream) -> Unit): String? {
        dir.mkdirs()
        val tmp = File(dir, tmpName)
        val wrote = runCatching { tmp.outputStream().use(write) }
        if (wrote.isFailure) { tmp.delete(); return wrote.exceptionOrNull()?.message ?: "Copy failed." }
        val backup = File(dir, target.name + ".bak")
        backup.delete()
        val hadOld = target.isFile && target.renameTo(backup)
        if (!tmp.renameTo(target)) {
            tmp.delete()
            if (hadOld) backup.renameTo(target)
            return "Could not save the file."
        }
        backup.delete()
        return null
    }

    private companion object {
        val IMAGE_TYPES = setOf("image/png", "image/jpeg", "image/webp")
    }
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

/** Reads at most [max] bytes (InputStream.readNBytes needs API 33). */
private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8 * 1024)
    while (out.size() < max) {
        val n = read(buf, 0, minOf(buf.size, max - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
