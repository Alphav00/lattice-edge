package dev.lattice.edge.download

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import dev.lattice.edge.graph
import java.io.File

/**
 * Debug builds only (#267): imports a model file without the file picker, through the same ModelImporter
 * calls as the Models cards, so phone tests run with no taps.
 *
 *     adb push model.litertlm /sdcard/Android/data/dev.lattice.edge/files/import/
 *     adb shell am broadcast -a dev.lattice.edge.debug.IMPORT -n dev.lattice.edge/.download.DebugImportReceiver \
 *         --es name model.litertlm [--es card chat|decision|gguf]
 *
 * Only a plain name inside the app's own import folder is read ([DebugImportRequest]). The manifest entry
 * requires android.permission.DUMP, which adb's shell holds and ordinary apps cannot get.
 * The result shows on the card and in logcat (tag LatticeDebugImport).
 */
class DebugImportReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val req = DebugImportRequest.parse(intent.getStringExtra("name"), intent.getStringExtra("card"))
        if (req is DebugImportRequest.Parsed.Bad) {
            Log.w(TAG, "refused: ${req.message}")
            return
        }
        req as DebugImportRequest.Parsed.Ok
        val dir = context.getExternalFilesDir(DebugImportRequest.FOLDER)
        val file = dir?.let { File(it, req.name) }
        if (file == null || !file.isFile) {
            Log.w(TAG, "refused: ${req.name} is not in ${dir?.absolutePath}")
            return
        }
        val uri = Uri.fromFile(file)
        val importer = context.graph.importer
        when (req.card) {
            DebugImportRequest.Card.CHAT -> importer.import(uri)
            DebugImportRequest.Card.DECISION -> importer.importDecision(uri)
            DebugImportRequest.Card.GGUF -> importer.importGguf(uri)
        }
        Log.i(TAG, "started: ${req.name} on the ${req.card.name.lowercase()} card")
    }

    private companion object {
        const val TAG = "LatticeDebugImport"
    }
}
