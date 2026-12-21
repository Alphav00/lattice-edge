package dev.lattice.edge.dream

import android.content.Context
import android.os.SystemClock
import dev.lattice.edge.engine.ContextCompressor
import dev.lattice.edge.engine.GemmaEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The background-model measurement (Status > Debug): the 10 summary prompts in the debug asset
 * background-eval.json (scripts/background_eval_prompts.py) run on Gemini Nano and on the Gemma background
 * conversation, one after the other. Per prompt: time, whether the summary kept the needle, and app PSS RAM.
 * The report (timings and the summaries of these synthetic chats, no user data) goes to the app's external
 * files folder for `adb pull`, and its first lines are returned for the screen.
 *
 * Not attempted: two conversations decoding at the same moment. LiteRT-LM decodes one conversation at a time
 * per Engine (docs/research/android-edge-ai-kb-2026-12-13 §10), so the app runs background work between turns.
 */
class BackgroundEval(private val ctx: Context, private val gemma: GemmaEngine, private val model: BackgroundModel) {
    data class Row(val id: String, val engine: String, val ms: Long?, val kept: Boolean?, val pssMb: Long, val text: String?)

    suspend fun run(onProgress: (String) -> Unit): String {
        val prompts = load() ?: return "Not in this build: the measurement set ships in debug builds only."
        val rows = ArrayList<Row>()
        val pss0 = pssMb()
        onProgress("Loading the chat model…")
        val loadErr = gemma.load()
        val pssLoaded = pssMb()
        for ((i, p) in prompts.withIndex()) {
            onProgress("Prompt ${i + 1} of ${prompts.size}: Nano")
            val t0 = SystemClock.elapsedRealtime()
            val nano = model.nanoText(p.prompt)
            rows += Row(p.id, "nano", nano?.let { SystemClock.elapsedRealtime() - t0 }, nano?.let { keeps(it, p.keep) }, pssMb(), nano)
            onProgress("Prompt ${i + 1} of ${prompts.size}: LiteRT-LM background")
            val t1 = SystemClock.elapsedRealtime()
            val bg = if (loadErr == null) model.gemmaOnly(p.prompt, ContextCompressor.SUMMARY_TOKENS) else null
            rows += Row(p.id, "gemma-background", bg?.let { SystemClock.elapsedRealtime() - t1 }, bg?.let { keeps(it, p.keep) }, pssMb(), bg)
        }
        val report = report(rows, pss0, pssLoaded, loadErr)
        val file = withContext(Dispatchers.IO) {
            val dir = File(ctx.getExternalFilesDir(null), "background-eval").apply { mkdirs() }
            File(dir, "background-eval-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())}.md").also { it.writeText(report) }
        }
        return report.lineSequence().take(SUMMARY_LINES).joinToString("\n") + "\n\nFull report: ${file.absolutePath}"
    }

    private data class Prompt(val id: String, val keep: String, val prompt: String)

    private suspend fun load(): List<Prompt>? = withContext(Dispatchers.IO) {
        runCatching {
            val arr = Json.parseToJsonElement(ctx.assets.open(ASSET).bufferedReader().readText()) as JsonArray
            arr.map { (it as JsonObject).let { o -> Prompt(o.getValue("id").jsonPrimitive.content, o.getValue("keep").jsonPrimitive.content, o.getValue("prompt").jsonPrimitive.content) } }
        }.getOrNull()
    }

    private fun keeps(text: String, keep: String) = text.contains(keep, ignoreCase = true)

    private fun pssMb(): Long = android.os.Debug.getPss() / 1024

    private fun report(rows: List<Row>, pss0: Long, pssLoaded: Long, loadErr: String?): String = buildString {
        fun line(engine: String) {
            val mine = rows.filter { it.engine == engine }
            val done = mine.filter { it.ms != null }
            val avg = if (done.isEmpty()) "-" else "${done.sumOf { it.ms!! } / done.size} ms"
            append("- $engine: answered ${done.size}/${mine.size}, kept the fact ${mine.count { it.kept == true }}/${mine.size}, average $avg, peak app RAM ${mine.maxOfOrNull { it.pssMb } ?: 0} MB\n")
        }
        append("Background model measurement\n")
        line("nano")
        line("gemma-background")
        append("- app RAM: $pss0 MB before, $pssLoaded MB with the chat model loaded")
        append(loadErr?.let { " (model load failed: $it)" }.orEmpty()).append('\n')
        gemma.backgroundRefusal?.let { append("- second conversation refused: $it\n") }
        append("- two conversations decoding at once: not attempted (LiteRT-LM decodes one conversation per Engine at a time)\n")
        append("\n| prompt | engine | ms | kept | app RAM MB |\n|---|---|---|---|---|\n")
        for (r in rows) append("| ${r.id} | ${r.engine} | ${r.ms ?: "-"} | ${r.kept ?: "-"} | ${r.pssMb} |\n")
        append("\n## Summaries\n")
        for (r in rows) append("\n### ${r.id} ${r.engine}\n${r.text ?: "(no answer)"}\n")
    }

    companion object {
        const val ASSET = "background-eval.json"
        private const val SUMMARY_LINES = 6
    }
}
