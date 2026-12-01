package dev.lattice.edge.download

import android.content.Context
import android.net.Uri
import dev.lattice.edge.engine.GemmaEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

/** Copies a user-picked .litertlm (Storage Access Framework) into app-specific storage. */
class ModelImporter(
    private val ctx: Context,
    private val gemma: GemmaEngine,
    private val scope: CoroutineScope,
) {
    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status.asStateFlow()

    fun import(uri: Uri) {
        scope.launch(Dispatchers.IO) {
            val target = gemma.modelFile
            target.parentFile?.mkdirs()
            val part = File(target.parentFile, target.name + ".import")
            try {
                _status.value = "Importing..."
                val input = ctx.contentResolver.openInputStream(uri) ?: error("Cannot open file")
                input.use { src ->
                    FileOutputStream(part).use { out ->
                        val buf = ByteArray(1 shl 16)
                        var done = 0L
                        var last = 0L
                        while (true) {
                            val n = src.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (done - last > 50_000_000) { last = done; _status.value = "Imported ${done / 1_000_000} MB..." }
                        }
                    }
                }
                GemmaEngine.validateModelFile(part)?.let { error(it) }
                gemma.release()
                if (target.exists()) target.delete()
                check(part.renameTo(target)) { "Could not move model into place" }
                _status.value = "Imported ${target.length() / 1_000_000} MB"
            } catch (e: Exception) {
                part.delete()
                _status.value = "Import failed: ${e.message}"
            }
        }
    }
}
