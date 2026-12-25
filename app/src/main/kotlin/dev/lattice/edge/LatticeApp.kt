package dev.lattice.edge

import android.app.Application
import android.content.Context
import android.os.Process
import android.os.SystemClock
import dev.lattice.edge.debug.StrictModeWatch

class LatticeApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        // Debug builds only: installed first, so the app graph's own start-up work is watched too (hardening H1-H3).
        StrictModeWatch.install(this)
        val t0 = SystemClock.uptimeMillis()
        graph = AppGraph(this)
        val now = SystemClock.uptimeMillis()
        val graphMs = now - t0
        val startMs = now - Process.getStartUptimeMillis()
        StrictModeWatch.graphMs = graphMs
        StrictModeWatch.startMs = startMs
        // Every build: the start-up cost lands in Status > Debug and the journal, for before-and-after numbers (H2).
        graph.debugLog.add("startup", durationMs = graphMs, detail = "app graph $graphMs ms; process start to app ready $startMs ms")
        // Which build this is, in the Debug panel and the journal.
        graph.debugLog.add("build", detail = BuildConfig.BUILD_LABEL)
    }
}

val Context.graph: AppGraph get() = (applicationContext as LatticeApp).graph
