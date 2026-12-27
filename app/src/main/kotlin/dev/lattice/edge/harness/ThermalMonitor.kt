package dev.lattice.edge.harness

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executor

/**
 * In-process thermal monitor backed solely by [PowerManager.OnThermalStatusChangedListener].
 *
 * Tracks NONE / LIGHT / MODERATE / SEVERE / CRITICAL (and higher) transitions without ADB,
 * shell exec, or dumpsys.
 */
class ThermalMonitor(
    context: Context,
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val executor: Executor = Executor { command -> command.run() },
) {
    private val powerManager: PowerManager =
        context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager

    @Volatile
    private var initialStatus: ThermalLevel = ThermalLevel.fromAndroidStatus(powerManager.currentThermalStatus)
    private val tracker = ThermalTransitionTracker(initialLevel = initialStatus)

    private val _summary = MutableStateFlow(tracker.summary(initial = initialStatus))
    val summary: StateFlow<ThermalSummary> = _summary.asStateFlow()

    @Volatile
    private var registered = false

    private val listener = PowerManager.OnThermalStatusChangedListener { status ->
        val level = ThermalLevel.fromAndroidStatus(status)
        if (tracker.record(level, clockMs()) != null) {
            _summary.value = tracker.summary(initial = initialStatus)
        }
    }

    fun start() {
        if (registered) return
        val current = ThermalLevel.fromAndroidStatus(powerManager.currentThermalStatus)
        initialStatus = current
        tracker.reset(initialLevel = current)
        _summary.value = tracker.summary(initial = current)
        powerManager.addThermalStatusListener(executor, listener)
        registered = true
    }

    fun stop() {
        if (!registered) return
        powerManager.removeThermalStatusListener(listener)
        registered = false
    }

    fun currentLevel(): ThermalLevel = ThermalLevel.fromAndroidStatus(powerManager.currentThermalStatus)

    fun snapshot(): ThermalSummary = tracker.summary(initial = initialStatus)

    fun isCriticalOrAbove(): Boolean = currentLevel().androidStatus >= ThermalLevel.CRITICAL.androidStatus
}
