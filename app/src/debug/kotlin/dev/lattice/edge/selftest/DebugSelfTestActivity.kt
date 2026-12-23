package dev.lattice.edge.selftest

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import dev.lattice.edge.ui.theme.LatticeEdgeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * Debug builds only. Launch manually or via:
 *   adb shell am start -n dev.lattice.edge/.selftest.DebugSelfTestActivity
 */
class DebugSelfTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val registry = DebugSelfTestBaseline.createRegistry(
            snapshotProvider = { captureDecorSnapshot() },
        )
        setContent {
            LatticeEdgeTheme {
                DebugSelfTestScreen(registry = registry)
            }
        }
    }

    private suspend fun captureDecorSnapshot(): DebugSelfTestSnapshot? = withContext(Dispatchers.Main) {
        val decor = window?.decorView ?: return@withContext null
        if (decor.width <= 0 || decor.height <= 0) return@withContext null
        val scale = 0.25f
        val w = (decor.width * scale).toInt().coerceAtLeast(1)
        val h = (decor.height * scale).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.scale(scale, scale)
            decor.draw(canvas)
            val bytes = ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.size()
            }
            DebugSelfTestSnapshot(
                label = "selftest_decor_smoke",
                byteCount = bytes,
                mimeType = "image/png",
            )
        } finally {
            bitmap.recycle()
        }
    }
}
