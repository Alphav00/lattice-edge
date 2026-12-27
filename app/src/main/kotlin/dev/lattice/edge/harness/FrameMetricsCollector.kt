package dev.lattice.edge.harness

import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process frame telemetry collector using [Window.OnFrameMetricsAvailableListener].
 *
 * Captures microsecond 60fps durations (`TOTAL_DURATION` converted ns -> us), vsync jitter,
 * and dropped frame counts into a bounded primitive-array [FrameMetricsAggregator].
 */
class FrameMetricsCollector(
    capacity: Int = 4096,
    budgetUs: Long = FrameMetricsAggregator.DEFAULT_60FPS_BUDGET_US,
) {
    private val aggregator = FrameMetricsAggregator(capacity = capacity, budgetUs = budgetUs)

    private val _latest = MutableStateFlow(aggregator.snapshot())
    val latest: StateFlow<FrameMetricsSnapshot> = _latest.asStateFlow()

    private var handlerThread: HandlerThread? = null
    private var attachedWindow: Window? = null
    private var samplesSinceEmit: Int = 0

    private val listener = Window.OnFrameMetricsAvailableListener { _, frameMetrics, _ ->
        val totalNs = frameMetrics.getMetric(FrameMetrics.TOTAL_DURATION)
        if (totalNs >= 0L) {
            aggregator.recordDurationNs(totalNs)
            samplesSinceEmit += 1
            if (samplesSinceEmit >= EMIT_EVERY_N_FRAMES) {
                samplesSinceEmit = 0
                _latest.value = aggregator.snapshot()
            }
        }
    }

    fun attach(window: Window) {
        detach()
        aggregator.reset()
        samplesSinceEmit = 0
        val thread = HandlerThread("lattice-frame-metrics").apply { start() }
        handlerThread = thread
        attachedWindow = window
        window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
    }

    fun detach() {
        val window = attachedWindow
        if (window != null) {
            runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
        }
        attachedWindow = null
        handlerThread?.quitSafely()
        handlerThread = null
        _latest.value = aggregator.snapshot()
    }

    fun snapshot(): FrameMetricsSnapshot = aggregator.snapshot()

    companion object {
        private const val EMIT_EVERY_N_FRAMES = 30
    }
}
