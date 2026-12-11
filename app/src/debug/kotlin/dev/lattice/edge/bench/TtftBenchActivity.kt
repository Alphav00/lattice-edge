package dev.lattice.edge.bench

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.debug.TurnRecorder
import dev.lattice.edge.engine.TurnStats
import dev.lattice.edge.graph
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.router.FallbackPolicy
import dev.lattice.edge.router.RouteRequest
import dev.lattice.edge.router.RouterEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Debug builds only: times first-token generation for each engine with no taps, for scripts/pixel-e2e.ps1.
 *
 *   adb shell am start -W -n dev.lattice.edge/.bench.TtftBenchActivity --es engines NANO,GEMMA,GGUF,OWUI,AUTO --ei runs 3
 *
 * Each named engine is pinned through the real [dev.lattice.edge.router.Router] with fallback off, so the
 * time is that engine's own (model load included on the first run). AUTO is one normal routed turn with the
 * default fallback. Prompts are fixed; nothing typed by a person is used, and no chat is saved. Results go to
 * files/ttft-bench.json (read with run-as); the screen shows progress so the script can take screenshots.
 * An activity, not a service, because Gemini Nano refuses requests from the background.
 */
class TtftBenchActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var view: TextView
    private val lines = StringBuilder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        view = TextView(this).apply {
            setTextColor(Color.WHITE); setBackgroundColor(Color.rgb(10, 14, 24)); textSize = 15f
            setPadding(40, 120, 40, 40); typeface = android.graphics.Typeface.MONOSPACE
        }
        setContentView(ScrollView(this).apply { addView(view) })

        val targets = (intent.getStringExtra("engines") ?: DEFAULT_TARGETS).split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }
        val runs = intent.getIntExtra("runs", 3).coerceIn(1, 10)
        val timeoutMs = intent.getIntExtra("timeoutSec", 120).coerceIn(10, 600) * 1000L
        val out = File(filesDir, OUT_FILE)
        out.delete()
        File(filesDir, "$OUT_FILE.tmp").delete()
        scope.launch { runAll(targets, runs, timeoutMs, out) }
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun show(s: String) {
        Log.i(TAG, s)
        lines.append(s).append('\n')
        view.text = lines
    }

    private suspend fun runAll(targets: List<String>, runs: Int, timeoutMs: Long, out: File) {
        val results = JSONArray()
        show("TTFT BENCH  runs=$runs  timeout=${timeoutMs / 1000}s")
        for (target in targets) {
            val pin = if (target == "AUTO") null else runCatching { EngineId.valueOf(target) }.getOrNull()
            if (target != "AUTO" && pin == null) { show("$target: unknown engine, skipped"); continue }
            for (run in 1..runs) {
                show("STAGE $target run $run/$runs ...")
                val r = runOne(target, pin, run, PROMPTS[(run - 1) % PROMPTS.size], timeoutMs)
                results.put(r)
                show("  $target #$run  ttft=${r.optString("ttftMs", "-")} ms  total=${r.optString("totalMs", "-")} ms  " +
                    "engine=${r.optString("answeredBy", "-")}  ${r.getString("outcome")} ${r.optString("detail")}".trimEnd())
            }
        }
        val json = JSONObject().put("build", packageManager.getPackageInfo(packageName, 0).longVersionCode)
            .put("finishedAt", System.currentTimeMillis()).put("results", results)
        val tmp = File(filesDir, "$OUT_FILE.tmp")
        tmp.writeText(json.toString(2))
        tmp.renameTo(out)
        show("DONE  ${results.length()} runs  -> files/$OUT_FILE")
    }

    private suspend fun runOne(target: String, pin: EngineId?, run: Int, prompt: String, timeoutMs: Long): JSONObject {
        val req = RouteRequest(
            history = listOf(ChatMsg(Role.USER, prompt)),
            toolsEnabled = false,
            fallback = if (pin == null) FallbackPolicy() else FallbackPolicy(enabled = false, pin = pin),
            ephemeral = true,
            maxTokens = 64,
        )
        val r = JSONObject().put("target", target).put("run", run)
        val t0 = SystemClock.elapsedRealtime()
        var started: String? = null
        var engine: String? = null
        var engineStart = t0
        var first: Long? = null
        var firstSinceEngine: Long? = null
        var chars = 0
        val fallbacks = JSONArray()
        // Per-turn stats (#144): the same TurnRecorder the chat uses, on a throwaway log so the bench leaves the Debug panel alone.
        val recorder = TurnRecorder(DebugLog(capacity = 20), clock = SystemClock::elapsedRealtime)
        var outcome = "timeout"
        var detail = ""
        withTimeoutOrNull(timeoutMs) {
            graph.router.run(req).takeWhile { ev ->
                recorder.on(ev)
                when (ev) {
                    is RouterEvent.Started -> { started = ev.engine.name; engine = ev.engine.name; engineStart = SystemClock.elapsedRealtime() }
                    is RouterEvent.FellBack -> {
                        fallbacks.put("${ev.from.name}->${ev.to.name}: ${ev.reason.take(120)}")
                        engine = ev.to.name; engineStart = SystemClock.elapsedRealtime()
                    }
                    is RouterEvent.Event -> when (val e = ev.event) {
                        is ChatEvent.Token -> {
                            if (first == null) {
                                val now = SystemClock.elapsedRealtime()
                                first = now - t0; firstSinceEngine = now - engineStart
                            }
                            chars += e.text.length
                        }
                        ChatEvent.Done -> { outcome = if (first != null) "ok" else "empty"; return@takeWhile false }
                        is ChatEvent.Error -> { outcome = "error"; detail = e.message.take(200); return@takeWhile false }
                        else -> Unit
                    }
                    else -> Unit
                }
                true
            }.collect {}
        }
        if (outcome == "timeout") detail = if (started == null) "no engine started (stuck routing)" else "no Done within ${timeoutMs / 1000}s"
        r.put("outcome", outcome).put("detail", detail).put("routeStarted", started ?: JSONObject.NULL)
            .put("answeredBy", if (first != null) engine else JSONObject.NULL)
            .put("ttftMs", first ?: JSONObject.NULL).put("ttftEngineMs", firstSinceEngine ?: JSONObject.NULL)
            .put("totalMs", SystemClock.elapsedRealtime() - t0).put("chars", chars).put("fallbacks", fallbacks)
        r.put("stats", recorder.stats?.let(::statsJson) ?: JSONObject.NULL)
        return r
    }

    /** [TurnStats] as JSON: numbers, engine and part names only. */
    private fun statsJson(s: TurnStats): JSONObject {
        val parts = JSONObject()
        s.parts.forEach { (p, t) -> parts.put(p.key, t) }
        fun n(v: Any?): Any = v ?: JSONObject.NULL
        return JSONObject().put("engine", s.engine).put("backend", n(s.backend))
            .put("promptTokensEst", s.promptTokensEst).put("windowTokens", n(s.windowTokens)).put("trimmed", s.trimmedCount)
            .put("loadMs", n(s.loadMs)).put("ttftMs", n(s.ttftMs)).put("totalMs", s.totalMs)
            .put("outputChars", s.outputChars).put("thinkingChars", s.thinkingChars)
            .put("outputTokens", s.outputTokens).put("outputEstimated", s.outputEstimated)
            .put("decodeTokPerSec", n(s.decodeTokPerSec)).put("prefillTokPerSec", n(s.prefillTokPerSec))
            .put("parts", parts)
    }

    companion object {
        const val TAG = "LatticeTtft"
        const val OUT_FILE = "ttft-bench.json"
        const val DEFAULT_TARGETS = "NANO,GEMMA,GGUF,OWUI,AUTO"
        /** Fixed, harmless prompts; one per run so a reply cache cannot fake a fast first token. */
        val PROMPTS = listOf(
            "Name three primary colors.",
            "What is the capital of France?",
            "Give one word that rhymes with cat.",
            "Count from one to five.",
            "Name a fruit that is yellow.",
        )
    }
}
