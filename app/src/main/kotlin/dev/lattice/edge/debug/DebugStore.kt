package dev.lattice.edge.debug

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Keeps the Debug panel's events in `files/debug-events.tsv` so they survive the app being killed (#61).
 * Every read and write runs on one background thread, in the order asked (hardening H2/H3): the start-up
 * never reads the file on the main thread, and a burst of events writes the file once with the newest list
 * rather than once per event.
 */
class DebugStore internal constructor(
    private val file: File,
    private val io: Executor,
) {
    constructor(ctx: Context) : this(File(ctx.filesDir, "debug-events.tsv"), Executors.newSingleThreadExecutor())

    private val pending = AtomicReference<List<DebugEvent>?>(null)

    /** How many times the file was written; for tests and the Debug panel. */
    val writes = AtomicInteger(0)

    fun load(): List<DebugEvent> =
        runCatching { DebugLog.decode(file.takeIf { it.isFile }?.readText()) }.getOrDefault(emptyList())

    /**
     * Reads the saved events on the store's thread and hands them to [log]. Queued before any save, so the
     * file is read before this run's first write replaces it.
     */
    fun loadInto(log: DebugLog) {
        io.execute { runCatching { log.restore(load()) } }
    }

    /**
     * Writes off the caller's thread; a temp file plus rename keeps a half-written list from being read.
     * Only the newest list is written: saves that arrive while one is queued replace it.
     */
    fun save(events: List<DebugEvent>) {
        if (pending.getAndSet(events) != null) return
        io.execute {
            val latest = pending.getAndSet(null) ?: return@execute
            runCatching {
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(DebugLog.encode(latest))
                if (!tmp.renameTo(file)) file.writeText(DebugLog.encode(latest))
                writes.incrementAndGet()
            }
        }
    }
}

/**
 * Finds how the app's process ended last time (#61). Android keeps this per package; on each start
 * the exits newer than the last one seen are added to the Debug panel, so a native crash, an ANR
 * or a low-memory kill shows up on the next launch.
 */
object ExitReasons {
    private const val PREFS = "debug"
    private const val KEY_LAST_SEEN = "last_exit_seen_ms"
    private const val MAX_EXITS = 10

    fun record(ctx: Context, log: DebugLog) {
        runCatching {
            val am = ctx.getSystemService(ActivityManager::class.java) ?: return
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val seen = prefs.getLong(KEY_LAST_SEEN, 0L)
            var newest = seen
            for (info in am.getHistoricalProcessExitReasons(ctx.packageName, 0, MAX_EXITS)) {
                if (info.timestamp <= seen) continue
                newest = maxOf(newest, info.timestamp)
                val kind = kindOf(info.reason) ?: continue
                log.add(kind, detail = detailOf(info), atMillis = info.timestamp)
            }
            if (newest != seen) prefs.edit().putLong(KEY_LAST_SEEN, newest).apply()
        }
    }

    /** Exits worth showing; a normal exit, a user stop or an app update returns null. */
    fun kindOf(reason: Int): String? = when (reason) {
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash_native"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_ANR -> "anr"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
        ApplicationExitInfo.REASON_SIGNALED -> "signaled"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive_resources"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "init_failure"
        else -> null
    }

    private fun detailOf(info: ApplicationExitInfo): String =
        listOfNotNull(
            info.processName,
            info.description?.takeIf { it.isNotBlank() },
            "status ${info.status}",
        ).joinToString(", ")
}
