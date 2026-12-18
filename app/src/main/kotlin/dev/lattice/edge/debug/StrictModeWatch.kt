package dev.lattice.edge.debug

import android.app.Application
import android.content.pm.ApplicationInfo
import android.os.StrictMode
import android.os.strictmode.Violation
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Debug builds only (hardening H1-H3): StrictMode watches the main thread for disk and network work and slow
 * calls, and the whole app for leaked closeables, receivers, SQLite cursors and activities. Each hit is counted
 * by kind and by the app's own frame it came from, and Status > Debug shows the list, so a phone run gives
 * before-and-after numbers without logcat. Hits are also logged under the tag StrictMode. Release and qa
 * builds (not debuggable) install nothing.
 */
object StrictModeWatch {
    data class Site(val kind: String, val where: String, val count: Int)

    private val counts = ConcurrentHashMap<String, AtomicInteger>()
    private val total = AtomicInteger(0)

    @Volatile var installed = false
        private set

    /** Milliseconds to build the app graph, and from process start until the app was ready; null before start-up ends. */
    @Volatile var graphMs: Long? = null
    @Volatile var startMs: Long? = null

    fun install(app: Application) {
        if (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val listener = Executors.newSingleThreadExecutor { r -> Thread(r, "strictmode-watch").apply { isDaemon = true } }
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectDiskReads().detectDiskWrites().detectNetwork().detectCustomSlowCalls().detectResourceMismatches()
                .penaltyLog()
                .penaltyListener(listener) { record(it) }
                .build(),
        )
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder()
                .detectLeakedClosableObjects().detectLeakedRegistrationObjects().detectLeakedSqlLiteObjects().detectActivityLeaks()
                .penaltyLog()
                .penaltyListener(listener) { record(it) }
                .build(),
        )
        installed = true
    }

    private fun record(v: Violation) {
        val kind = v.javaClass.simpleName.removeSuffix("Violation")
        val frame = v.stackTrace.firstOrNull { it.className.startsWith(APP_PACKAGE) && !it.className.startsWith(SELF) }
        val where = frame?.let { "${it.className.removePrefix("$APP_PACKAGE.")}.${it.methodName}:${it.lineNumber}" } ?: "outside the app's code"
        siteHit(kind, where)
    }

    /** Counts one hit; split out so the counting can be tested without StrictMode. */
    internal fun siteHit(kind: String, where: String) {
        total.incrementAndGet()
        counts.computeIfAbsent("$kind\t$where") { AtomicInteger(0) }.incrementAndGet()
    }

    fun total(): Int = total.get()

    /** The [n] call sites with the most hits, most first. */
    fun top(n: Int = 8): List<Site> = counts.entries
        .map { (k, v) -> Site(k.substringBefore('\t'), k.substringAfter('\t'), v.get()) }
        .sortedWith(compareByDescending<Site> { it.count }.thenBy { it.where })
        .take(n)

    fun reset() { counts.clear(); total.set(0) }

    private const val APP_PACKAGE = "dev.lattice.edge"
    private const val SELF = "dev.lattice.edge.debug.StrictModeWatch"
}
