package dev.lattice.edge.dream

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Two distinct models at once (Status > Debug): the LiteRT-LM chat model and the GGUF model, each decoding
 * the same fixed prompt alone, then both at the same moment. Per run: time, characters out, rough tokens per
 * second, app RAM (PSS) and the phone's free RAM. The report (timings only, a synthetic prompt, no user
 * data) goes to the app's external files folder for `adb pull`; its first lines are returned for the screen.
 * Answers the questions behind "foreground model plus a small background model": do both stay loaded,
 * how much slower is each while the other decodes, and how close to the memory limit does it get.
 */
class TwoModelEval(private val ctx: Context, private val a: ChatEngine, private val b: ChatEngine) {
    data class Run(val label: String, val ms: Long?, val chars: Int, val pssMb: Long, val freeMb: Long, val error: String?) {
        /** About four characters a token. */
        val tokensPerSecond: Double? get() = ms?.takeIf { it > 0 && chars > 0 }?.let { chars / 4.0 / (it / 1000.0) }
    }

    suspend fun run(onProgress: (String) -> Unit): String {
        val rows = ArrayList<Run>()
        onProgress("Model A alone")
        rows += one("A (LiteRT-LM) alone", a)
        onProgress("Model B alone")
        rows += one("B (GGUF) alone", b)
        onProgress("Both at once")
        val both = coroutineScope {
            val x = async { one("A while B decodes", a) }
            val y = async { one("B while A decodes", b) }
            listOf(x.await(), y.await())
        }
        rows += both
        onProgress("Model A again")
        rows += one("A again (did loading B drop it?)", a)
        val report = report(rows)
        val file = withContext(Dispatchers.IO) {
            val dir = File(ctx.getExternalFilesDir(null), "two-model-eval").apply { mkdirs() }
            File(dir, "two-model-eval-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())}.md").also { it.writeText(report) }
        }
        return report.lineSequence().take(SUMMARY_LINES).joinToString("\n") + "\n\nFull report: ${file.absolutePath}"
    }

    private suspend fun one(label: String, engine: ChatEngine): Run {
        val t0 = SystemClock.elapsedRealtime()
        var chars = 0
        var error: String? = null
        val finished = withTimeoutOrNull(TIMEOUT_MS) {
            runCatching {
                engine.stream(listOf(ChatMsg(Role.USER, PROMPT)), emptyList()).collect { e ->
                    when (e) {
                        is ChatEvent.Token -> chars += e.text.length
                        is ChatEvent.Error -> error = e.message.take(120)
                        else -> {}
                    }
                }
            }.onFailure { error = it.javaClass.simpleName + ": " + (it.message ?: "").take(100) }
            true
        }
        val ms = SystemClock.elapsedRealtime() - t0
        if (finished == null) error = "no finish in ${TIMEOUT_MS / 1000} s"
        return Run(label, ms.takeIf { error == null }, chars, android.os.Debug.getPss() / 1024, freeMb(), error)
    }

    private fun freeMb(): Long {
        val am = ctx.getSystemService(ActivityManager::class.java) ?: return -1
        return ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem / (1024 * 1024)
    }

    private fun report(rows: List<Run>) = buildString {
        append("Two models at once\n")
        for (r in rows) {
            val speed = r.tokensPerSecond?.let { "%.1f tok/s".format(Locale.ROOT, it) } ?: "-"
            append("- ${r.label}: ${r.ms ?: "-"} ms, ${r.chars} chars, $speed, app RAM ${r.pssMb} MB, phone free ${r.freeMb} MB${r.error?.let { " ERROR $it" }.orEmpty()}\n")
        }
        val alone = rows.firstOrNull { it.label.startsWith("A (") }?.tokensPerSecond
        val together = rows.firstOrNull { it.label.startsWith("A while") }?.tokensPerSecond
        if (alone != null && together != null) append("- A slows to ${(100 * together / alone).toInt()} percent of its solo speed while B decodes\n")
    }

    companion object {
        const val PROMPT = "Write a clear paragraph of about 120 words explaining how a phone keeps a long conversation short by summarising its older messages."
        private const val TIMEOUT_MS = 180_000L
        private const val SUMMARY_LINES = 8
    }
}
