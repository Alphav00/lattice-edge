package dev.lattice.edge.debug

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import dev.lattice.edge.engine.TurnStats
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * The on-phone journal (see [JournalFormat]): every [DebugEvent] is also appended to a day file in the
 * app's own external folder, `Android/data/dev.lattice.edge/files/telemetry/`, which `adb pull` can
 * copy with no root and no debug build (scripts/pull-journal.ps1). Cloud backup and device transfer
 * exclude that folder (data_extraction_rules.xml), and nothing here is sent anywhere.
 *
 * Writes happen on one background thread in the order given, so [append] never blocks the caller.
 * Each finished chat turn is followed by a `device` line (memory, battery, heat) so a slow turn can be
 * read against the state of the phone. Turned off, nothing is written; files already there stay until
 * [clear] or the [JournalPolicy] limits remove them.
 */
class JournalStore(
    private val ctx: Context,
    /** Names this app start in every line. */
    private val session: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val prefs = ctx.getSharedPreferences("debug", Context.MODE_PRIVATE)
    private val io = Executors.newSingleThreadExecutor()
    private var lastFile: String? = null
    private var fullMarked: String? = null

    // Read on the journal's own thread in [start] (hardening H2): reading prefs here blocked the main thread
    // while the file loaded. Until then events are queued as if on; the queued writes check again.
    @Volatile
    private var on = true

    var enabled: Boolean
        get() = on
        set(value) {
            on = value
            prefs.edit().putBoolean(KEY_ON, value).apply()
        }

    /** Writes the `session_start` line and removes days past the limits. Call once, when the app starts. */
    fun start() {
        io.execute {
            on = prefs.getBoolean(KEY_ON, true)
            if (on) runCatching { write(DebugEvent(clock(), "session_start", detail = Snapshot.start(ctx))) }
        }
    }

    fun append(e: DebugEvent) {
        if (!on) return
        io.execute {
            if (!on) return@execute
            runCatching {
                write(e)
                if (e.kind == TurnStats.KIND) write(DebugEvent(clock(), "device", detail = Snapshot.now(ctx)))
            }
        }
    }

    /** Appends an immutable, structured TRACE-level drop-log entry for a dropped, rejected, timed-out, or failed tool call. */
    fun appendTraceDrop(entry: TraceDropLog) {
        append(entry.toDebugEvent())
    }

    /** A line for the Status screen: how much is kept, and where to find it. */
    fun summary(): String {
        val files = journalFiles()
        val kb = files.sumOf { it.length() } / 1024
        return if (files.isEmpty()) NOTHING_SAVED else "${files.size} day file(s), $kb KB, newest ${files.last().name.removePrefix(JournalFormat.FILE_PREFIX).removeSuffix(JournalFormat.FILE_SUFFIX)}."
    }

    /** Deletes every journal file. */
    fun clear() {
        io.execute { runCatching { journalFiles().forEach { it.delete() }; lastFile = null } }
    }

    private fun dirPath(): File = ctx.getExternalFilesDir(DIR_NAME) ?: File(ctx.filesDir, DIR_NAME)

    private fun dir(): File = dirPath().also { it.mkdirs() }

    private fun journalFiles(): List<File> =
        dirPath().listFiles().orEmpty().filter { JournalFormat.dayOf(it.name) != null }.sortedBy { it.name }

    private fun write(e: DebugEvent) {
        val line = JournalFormat.encode(session, e) + "\n"
        val bytes = line.toByteArray(Charsets.UTF_8)
        // Today's file, by the time of writing: an exit reason dated days ago (ExitReasons) still lands in today's
        // file with its own `t`, so files stay in order and an old day is never recreated after pruning.
        val name = JournalFormat.fileName(maxOf(e.atMillis, clock()))
        val file = File(dir(), name)
        if (name != lastFile) {
            prune(name)
            lastFile = name
        }
        if (!JournalPolicy.canAppend(file.length(), bytes.size)) {
            // One marker per file, so the gap is visible; it may pass the cap by one short line.
            if (fullMarked != name) {
                fullMarked = name
                val mark = (JournalFormat.encode(session, DebugEvent(clock(), "journal_full", detail = "day file full; later events not kept")) + "\n").toByteArray(Charsets.UTF_8)
                FileOutputStream(file, true).use { it.write(mark) }
            }
            return
        }
        FileOutputStream(file, true).use { it.write(bytes) }
    }

    private fun prune(todayName: String) {
        val all = dir().listFiles().orEmpty()
        val doomed = JournalPolicy.toDelete(all.associate { it.name to it.length() }, todayName)
        all.filter { it.name in doomed }.forEach { it.delete() }
    }

    /** Numbers and words about the phone, never text of the user's. */
    private object Snapshot {
        fun start(ctx: Context): String {
            val v = runCatching {
                val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
                "${info.versionName} build ${info.longVersionCode}"
            }.getOrDefault("unknown")
            return "app $v; ${Build.MANUFACTURER} ${Build.MODEL}; android ${Build.VERSION.RELEASE} sdk ${Build.VERSION.SDK_INT}; ${now(ctx)}"
        }

        fun now(ctx: Context): String {
            val parts = ArrayList<String>()
            runCatching {
                val mi = ActivityManager.MemoryInfo()
                ctx.getSystemService(ActivityManager::class.java)?.getMemoryInfo(mi)
                parts += "mem free ${mi.availMem shr 20} of ${mi.totalMem shr 20} MB"
                parts += "low memory ${mi.lowMemory}"
            }
            runCatching {
                val bm = ctx.getSystemService(BatteryManager::class.java)
                if (bm != null) {
                    val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                    if (pct in 0..100) parts += "battery $pct%${if (bm.isCharging) " charging" else ""}"
                }
            }
            runCatching {
                val pm = ctx.getSystemService(PowerManager::class.java)
                if (pm != null) parts += "thermal ${pm.currentThermalStatus}"
            }
            runCatching {
                val sticky = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val t = sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
                if (t != Int.MIN_VALUE) parts += "battery temp ${t / 10.0} C"
            }
            return parts.joinToString("; ")
        }
    }

    companion object {
        const val DIR_NAME = "telemetry"
        const val NOTHING_SAVED = "Nothing saved yet."
        private const val KEY_ON = "journal_on"
    }
}
