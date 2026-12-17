package com.lattice.edge.qa

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.system.OsConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/**
 * Watches what the device does to the app while a sprint runs.
 *
 * - Crashes: a default [Thread.UncaughtExceptionHandler] that counts and then hands the throwable to
 *   the handler that was there before, so a crash still ends the process as it would have.
 * - Earlier deaths: [ActivityManager.getHistoricalProcessExitReasons] on API 30 and newer.
 * - Thermal: a [PowerManager.OnThermalStatusChangedListener] plus a poll of
 *   [PowerManager.getCurrentThermalStatus], so a missed callback cannot hide a throttle.
 * - Battery: [BatteryManager.BATTERY_PROPERTY_CURRENT_NOW] once a second, integrated into mAh.
 */
class SystemStabilityHook(
    context: Context,
    private val sampling: SamplingConfig,
    /** The app under test: the package whose earlier deaths the platform keeps. */
    private val appPackage: String,
    /** Called on the crashing thread, before the process dies, with the exception class name. */
    private val onFatalCrash: ((String) -> Unit)? = null,
) {
    private val appContext = context.applicationContext
    private val activityManager = appContext.getSystemService(ActivityManager::class.java)
    private val powerManager = appContext.getSystemService(PowerManager::class.java)
    private val batteryManager = appContext.getSystemService(BatteryManager::class.java)
    private val throttledFrom = QaThermal.fromName(sampling.throttledFromStatus) ?: PowerManager.THERMAL_STATUS_LIGHT

    private val crashCount = AtomicInteger(0)
    private val crashTypes = ConcurrentLinkedQueue<String>()
    private var previousHandler: Thread.UncaughtExceptionHandler? = null
    private var handlerInstalled = false

    private val thermalLock = Any()
    private var lastStatus = PowerManager.THERMAL_STATUS_NONE
    private var lastStatusAt = 0L
    private val peakStatus = AtomicInteger(0)
    private val thermalEvents = AtomicInteger(0)
    private val throttledMs = AtomicLong(0)

    private val batterySamples = AtomicInteger(0)
    private val batterySupported = AtomicBoolean(false)
    private val batteryCharging = AtomicBoolean(false)
    private val drainMicroAmpMs = AtomicLong(0)
    private var lastBatteryAt = 0L

    /** Crashes an earlier run left behind as markers, because that run never wrote a report. */
    private val pendingCrashCount = AtomicInteger(0)

    private var scope: CoroutineScope? = null
    private var thermalExecutor: ExecutorService? = null
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null

    @Volatile
    private var exitFacts = ExitFacts(ExitHistory(supported = false), 0, 0, 0, 0)

    /** Live numbers; the exit history only fills in when the hook stops. */
    private val _metrics = MutableStateFlow(buildMetrics(exitFacts))
    val metrics: StateFlow<StabilityMetrics> = _metrics.asStateFlow()

    /** Counts JVM crashes from here on. Idempotent; call it as early as the runner can. */
    fun installCrashHandler() {
        if (handlerInstalled) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        previousHandler = previous
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            crashCount.incrementAndGet()
            val type = throwable.javaClass.name
            if (crashTypes.size < MAX_CRASH_TYPES) crashTypes.add(type)
            try {
                onFatalCrash?.invoke(type)
            } catch (_: Throwable) {
                // Evidence first, crash second: nothing here may replace the throwable the runtime needs.
            }
            publish()
            if (previous != null) {
                previous.uncaughtException(thread, throwable)
            } else {
                // Nothing was installed, so do what the runtime would have done: the thread's group
                // prints it and the process dies. Swallowing it here would hide a crash.
                val group = thread.threadGroup
                if (group != null) {
                    group.uncaughtException(thread, throwable)
                } else {
                    throwable.printStackTrace()
                    Process.killProcess(Process.myPid())
                }
            }
        }
        handlerInstalled = true
    }

    /** Starts the thermal and battery windows. Call it when the measured loop begins. */
    fun startMonitoring() {
        if (scope != null) return
        synchronized(thermalLock) {
            lastStatus = PowerManager.THERMAL_STATUS_NONE
            lastStatusAt = 0L
        }
        peakStatus.set(0)
        thermalEvents.set(0)
        throttledMs.set(0)
        batterySamples.set(0)
        batterySupported.set(false)
        drainMicroAmpMs.set(0)
        lastBatteryAt = SystemClock.elapsedRealtime()

        val watcher = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = watcher

        val power = powerManager
        if (power != null) {
            onThermalStatus(power.currentThermalStatus)
            val executor = Executors.newSingleThreadExecutor()
            val listener = PowerManager.OnThermalStatusChangedListener { status -> onThermalStatus(status) }
            thermalExecutor = executor
            thermalListener = listener
            try {
                power.addThermalStatusListener(executor, listener)
            } catch (_: Exception) {
                // The poll below still sees every status change, so a refused listener costs nothing.
            }
            watcher.launch {
                while (true) {
                    delay(sampling.thermalPollIntervalMs)
                    onThermalStatus(power.currentThermalStatus)
                }
            }
        }

        val battery = batteryManager
        if (battery != null) {
            sampleBattery(battery)
            watcher.launch {
                while (true) {
                    delay(sampling.batterySampleIntervalMs)
                    sampleBattery(battery)
                }
            }
        }
        publish()
    }

    /** Closes the thermal and battery windows; the counts stay readable. Calling it twice is harmless. */
    fun stopMonitoring() {
        // Nothing to close means nothing to flush: a second call must not count the gap twice.
        val watcher = scope ?: return
        scope = null
        watcher.cancel()
        thermalListener?.let { listener ->
            try {
                powerManager?.removeThermalStatusListener(listener)
            } catch (_: Exception) {
                // The listener's executor is shut down below, so a refused removal cannot leak a callback.
            }
        }
        thermalListener = null
        thermalExecutor?.shutdown()
        thermalExecutor = null
        synchronized(thermalLock) {
            val now = SystemClock.elapsedRealtime()
            if (lastStatusAt > 0L && lastStatus >= throttledFrom) throttledMs.addAndGet(now - lastStatusAt)
            lastStatusAt = now
        }
        publish()
    }

    /** Stops everything, reads the exit history and puts the crash handler back. */
    fun stop(): StabilityMetrics {
        stopMonitoring()
        exitFacts = readExitHistory()
        publish()
        if (handlerInstalled) {
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
            handlerInstalled = false
        }
        return _metrics.value
    }

    /**
     * Counts the crash markers an earlier run left behind and moves them aside, so a crash that
     * killed the process before it could write a report still shows up in the next run's numbers.
     */
    fun collectPendingCrashMarkers(context: Context): Int {
        val dir = runCatching { QaArtifacts.directory(context) }.getOrNull() ?: return 0
        val markers = dir.listFiles { file ->
            file.name.startsWith(CRASH_MARKER_PREFIX) && file.name.endsWith(CRASH_MARKER_SUFFIX)
        }
        if (markers.isNullOrEmpty()) return 0
        val reported = File(dir, CRASH_MARKER_REPORTED_DIR)
        if (!reported.isDirectory && !reported.mkdirs()) return 0
        var moved = 0
        for (marker in markers) {
            val target = File(reported, marker.name)
            val movedMarker = runCatching {
                marker.copyTo(target, overwrite = true)
                marker.delete()
            }.isSuccess
            if (movedMarker) moved++
        }
        pendingCrashCount.set(moved)
        return moved
    }

    private fun onThermalStatus(status: Int) {
        synchronized(thermalLock) {
            val now = SystemClock.elapsedRealtime()
            val previous = lastStatus
            val previousAt = lastStatusAt
            lastStatus = status
            lastStatusAt = now
            if (previousAt > 0L && previous >= throttledFrom) throttledMs.addAndGet(now - previousAt)
            peakStatus.updateAndGet { max(it, status) }
            if (previousAt > 0L && status != previous) thermalEvents.incrementAndGet()
        }
        publish()
    }

    private fun sampleBattery(battery: BatteryManager) {
        // A phone on USB is usually charging, and then the current says nothing about drain.
        val status = runCatching { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_STATUS) }.getOrNull()
        batteryCharging.set(
            status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
        )
        val raw = runCatching { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) }.getOrNull() ?: return
        // The platform answers Integer.MIN_VALUE when the property is not supported on this device.
        if (raw == Int.MIN_VALUE) return
        val now = SystemClock.elapsedRealtime()
        val previousAt = lastBatteryAt
        lastBatteryAt = now
        batterySupported.set(true)
        batterySamples.incrementAndGet()
        // Negative is discharging; positive means a charger is feeding the battery, which is not drain.
        if (raw < 0 && previousAt > 0L) {
            val span = now - previousAt
            if (span in 1..MAX_BATTERY_SPAN_MS) drainMicroAmpMs.addAndGet((-raw).toLong() * span)
        }
    }

    private fun readExitHistory(): ExitFacts {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ExitFacts(ExitHistory(supported = false), 0, 0, 0, 0)
        val am = activityManager ?: return ExitFacts(ExitHistory(supported = false), 0, 0, 0, 0)
        val records = runCatching {
            am.getHistoricalProcessExitReasons(appPackage, 0, sampling.exitHistoryLimit)
        }.getOrNull() ?: return ExitFacts(ExitHistory(supported = false), 0, 0, 0, 0)
        val lowMemoryReporting = runCatching { ActivityManager.isLowMemoryKillReportSupported() }.getOrDefault(false)

        // The platform keeps the exit history of the whole app, so an exit from weeks ago must not
        // fail today's sprint. The window starts where the last written report ended: that report
        // already judged everything before its end, and a sprint that died after it wrote no report,
        // so its deaths are the ones counted here.
        val windowStart = previousReportEnd() ?: (System.currentTimeMillis() - DEFAULT_EXIT_LOOKBACK_MS)
        var anr = 0
        var oom = 0
        var inferred = 0
        var jvmCrashes = 0
        var nativeCrashes = 0
        var inWindow = 0
        var latest: ApplicationExitInfo? = null
        for (info in records) {
            if (latest == null) latest = info
            if (info.timestamp < windowStart) continue
            inWindow++
            when (info.reason) {
                ApplicationExitInfo.REASON_ANR -> anr++
                ApplicationExitInfo.REASON_LOW_MEMORY -> oom++
                ApplicationExitInfo.REASON_CRASH -> jvmCrashes++
                // A native crash (llama.cpp, LiteRT-LM JNI) skips the JVM handler and leaves no marker.
                ApplicationExitInfo.REASON_CRASH_NATIVE -> nativeCrashes++
                // Without low-memory-kill reporting a memory kill arrives as a SIGKILL instead.
                ApplicationExitInfo.REASON_SIGNALED -> if (!lowMemoryReporting && info.status == OsConstants.SIGKILL) {
                    oom++
                    inferred++
                }
            }
        }
        val history = ExitHistory(
            supported = true,
            records = records.size,
            recordsInWindow = inWindow,
            windowStartEpochMs = windowStart,
            latestEpochMs = latest?.timestamp,
            latestReason = latest?.let { reasonName(it.reason) },
            lowMemoryKillReporting = lowMemoryReporting,
            oomInferredFromSignal = inferred,
            historicalCrashCount = jvmCrashes + nativeCrashes,
        )
        return ExitFacts(history, anr, oom, jvmCrashes, nativeCrashes)
    }

    /**
     * When the last written report finished. Null when no report was ever written, which is the case
     * on the very first run.
     */
    private fun previousReportEnd(): Long? = runCatching {
        val file = File(QaArtifacts.directory(appContext), LATEST_REPORT_NAME)
        if (!file.isFile) null else QaJson.decode<QaSprintReport>(file.readText(Charsets.UTF_8)).finishedAtEpochMs
    }.getOrNull()

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        else -> "REASON_$reason"
    }

    private fun publish() {
        _metrics.value = buildMetrics(exitFacts)
    }

    private fun buildMetrics(facts: ExitFacts): StabilityMetrics {
        val peak = peakStatus.get()
        return StabilityMetrics(
            // A crash an earlier run never got to report still belongs to the sprint that caused it.
            // A JVM crash shows up both as a marker and as a REASON_CRASH record, so the larger of the
            // two counts it once; a native crash only shows up as a REASON_CRASH_NATIVE record.
            fatalCrashCount = crashCount.get() + max(pendingCrashCount.get(), facts.jvmCrashes) + facts.nativeCrashes,
            crashTypes = crashTypes.toList(),
            anrExitCount = if (facts.history.supported) facts.anr else null,
            oomKillCount = if (facts.history.supported) facts.oom else null,
            exitHistory = facts.history,
            peakThermalStatus = peak,
            peakThermalStatusName = QaThermal.name(peak),
            timeInThrottledStateMs = throttledMs.get(),
            throttledFromStatus = QaThermal.name(throttledFrom),
            thermalEvents = thermalEvents.get(),
            // Drain only means something while the battery is discharging.
            estimatedDrainMah = if (batterySupported.get() && !batteryCharging.get()) {
                drainMicroAmpMs.get() / MICRO_AMP_MS_PER_MAH
            } else {
                null
            },
            batterySamples = batterySamples.get(),
            batteryCurrentSupported = batterySupported.get(),
            batteryCharging = batteryCharging.get(),
            unreportedCrashCount = pendingCrashCount.get(),
        )
    }

    private data class ExitFacts(
        val history: ExitHistory,
        val anr: Int,
        val oom: Int,
        val jvmCrashes: Int,
        val nativeCrashes: Int,
    )

    companion object {
        /** The name of a crash marker: the prefix and the suffix the runner writes. */
        const val CRASH_MARKER_PREFIX = "qa-crash-"
        const val CRASH_MARKER_SUFFIX = ".json"
        /** Where the markers go once they have been counted. */
        const val CRASH_MARKER_REPORTED_DIR = "qa-crash-reported"

        /** The report the last sprint wrote, and the window it opens for the exit history. */
        private const val LATEST_REPORT_NAME = "qa-sprint-latest.json"
        /** How far back the exit history is read when no sprint has ever reported. */
        private const val DEFAULT_EXIT_LOOKBACK_MS = 24L * 60L * 60L * 1000L

        private const val MAX_CRASH_TYPES = 8
        /** A sampler that stalled this long is not a measurement any more. */
        private const val MAX_BATTERY_SPAN_MS = 10_000L
        /** 1 mAh is 3,600,000 microampere-seconds, which is 3,600,000,000 microampere-milliseconds. */
        private const val MICRO_AMP_MS_PER_MAH = 3_600_000_000.0
    }
}
