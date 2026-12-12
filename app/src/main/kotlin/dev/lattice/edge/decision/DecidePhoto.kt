package dev.lattice.edge.decision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Photos for the Decide screen, the way Google's Photo Check prepares them: decoded with EXIF rotation applied
 * (ImageDecoder does this), the long side cut to [MAX_SIDE_PX], re-encoded as JPEG in memory. The bytes are
 * what the model judges and what the screen shows, so the user sees exactly what was sent. Nothing is kept:
 * a camera capture is written to the app's cache only so the camera app can fill it, and is deleted as soon
 * as it is read. The gallery path uses the system photo picker, which needs no storage permission.
 */
object DecidePhoto {
    const val MAX_SIDE_PX = 768
    private const val JPEG_QUALITY = 88
    private const val MAX_BYTES = 4 * 1024 * 1024
    private const val DIR = "decide"
    private const val CAPTURE = "capture.jpg"

    /** Reads a picked image ([uri] from the photo picker) into downscaled JPEG bytes. Throws when it cannot. */
    suspend fun fromUri(context: Context, uri: Uri): ByteArray = withContext(Dispatchers.IO) {
        encode(ImageDecoder.createSource(context.contentResolver, uri))
    }

    /** A fresh cache file and its content Uri for the camera app to write a full-size photo into. */
    fun captureTarget(context: Context): Uri {
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        val file = File(dir, CAPTURE).apply { delete() }
        return FileProvider.getUriForFile(context, authority(context), file)
    }

    /** Reads the camera's capture into downscaled JPEG bytes and deletes the file. Throws when it cannot. */
    suspend fun fromCapture(context: Context): ByteArray = withContext(Dispatchers.IO) {
        val file = File(File(context.cacheDir, DIR), CAPTURE)
        try {
            require(file.length() > 0L) { "The camera returned no photo." }
            encode(ImageDecoder.createSource(file))
        } finally {
            file.delete()
        }
    }

    /** Deletes a capture the camera left behind (cancelled or failed). */
    fun clearCapture(context: Context) {
        runCatching { File(File(context.cacheDir, DIR), CAPTURE).delete() }
    }

    fun authority(context: Context): String = "${context.packageName}.decide"

    private fun encode(source: ImageDecoder.Source): ByteArray {
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val long = max(w, h)
            if (long > MAX_SIDE_PX) {
                val scale = MAX_SIDE_PX.toFloat() / long
                decoder.setTargetSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
            }
            // Software memory so the bitmap can be compressed; no hardware bitmap.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        try {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            val bytes = out.toByteArray()
            require(bytes.size <= MAX_BYTES) { "The photo is too large." }
            return bytes
        } finally {
            bitmap.recycle()
        }
    }
}
