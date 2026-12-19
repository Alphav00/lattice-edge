package dev.lattice.edge.assist

import android.content.Context
import dev.lattice.edge.graph
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Every step of the last hold-power attempt (Chi 2026-12-19: "Nothing happened when I held down the power
 * button"). Kept in SharedPreferences so it survives the process dying between the gesture and the panel,
 * shown in Settings > System > Assistant and logged to Status > Debug as "assist". Step words only: never
 * screen text.
 */
object AssistTrace {
    private const val PREFS = "assist_trace"
    private const val KEY = "last"

    /** True while Android has HexCore's VoiceInteractionService running in this process. */
    @Volatile var serviceRunning = false

    private val lock = Any()
    private var started = ""
    private val steps = ArrayList<String>()

    fun begin(ctx: Context, first: String) = synchronized(lock) {
        steps.clear()
        started = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        steps += first
        save(ctx)
    }

    fun step(ctx: Context, word: String) = synchronized(lock) {
        if (started.isEmpty()) started = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        steps += word
        save(ctx)
    }

    fun last(ctx: Context): String? =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)

    private fun save(ctx: Context) {
        val line = AssistSetup.attemptLine(started, steps)
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, line).apply()
        runCatching { ctx.graph.debugLog.add("assist", detail = "hold power: ${steps.last()}") }
    }
}
