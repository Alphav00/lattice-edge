package dev.lattice.edge.harness

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class BenchmarkUiState(
    val running: Boolean = false,
    val stage: BenchmarkStage = BenchmarkStage.IDLE,
    val progress: Float = 0f,
    val statusLine: String = "Ready for offline certification battery",
    val activeMode: String = LiteRtBenchmarkRunner.MODE_FALLBACK_SYNTHETIC_LOAD,
    val thermalSummary: ThermalSummary = ThermalSummary(
        initial = ThermalLevel.NONE,
        current = ThermalLevel.NONE,
        peak = ThermalLevel.NONE,
        transitionCount = 0,
        transitions = emptyList(),
    ),
    val frameMetrics: FrameMetricsSnapshot = FrameMetricsSnapshot(
        sampleCount = 0,
        droppedFrames = 0,
        budgetUs = FrameMetricsAggregator.DEFAULT_60FPS_BUDGET_US,
        p50Us = 0L,
        p95Us = 0L,
        p99Us = 0L,
        maxUs = 0L,
        meanUs = 0.0,
        vsyncJitterUs = 0.0,
        within60FpsBudget = true,
    ),
    val signedReceipt: SignedBenchmarkReceipt? = null,
    val completedAtMs: Long = 0L,
)

/**
 * Foreground service executing the 4-stage offline certification battery under a
 * [PowerManager.PARTIAL_WAKE_LOCK] with persistent notification progress.
 *
 * Stages:
 * 1. Thermal baseline via [ThermalMonitor]
 * 2. Frame metrics capture snapshot via [FrameMetricsCollector]
 * 3. In-process 15-minute LiteRT-LM soak (or synthetic matmul fallback) via [LiteRtBenchmarkRunner]
 * 4. Canonical v2.2 JSON receipt signing via [BenchmarkReceiptSigner]
 */
class AutonomousBenchmarkService : Service() {

    inner class LocalBinder : Binder() {
        val service: AutonomousBenchmarkService get() = this@AutonomousBenchmarkService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pipelineJob: Job? = null
    @Volatile
    private var activeRunToken: Long = 0L

    private lateinit var notificationManager: NotificationManager
    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var thermalMonitor: ThermalMonitor
    private lateinit var runner: LiteRtBenchmarkRunner
    private val signer = BenchmarkReceiptSigner()

    private val _state = MutableStateFlow(BenchmarkUiState())
    val state: StateFlow<BenchmarkUiState> = _state.asStateFlow()

    @Volatile
    private var frameMetricsProvider: () -> FrameMetricsSnapshot = {
        FrameMetricsSnapshot(
            sampleCount = 0,
            droppedFrames = 0,
            budgetUs = FrameMetricsAggregator.DEFAULT_60FPS_BUDGET_US,
            p50Us = 0L,
            p95Us = 0L,
            p99Us = 0L,
            maxUs = 0L,
            meanUs = 0.0,
            vsyncJitterUs = 0.0,
            within60FpsBudget = true,
        )
    }

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureChannel()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "dev.lattice.edge:AutonomousBenchmarkWakeLock",
        ).apply {
            setReferenceCounted(false)
        }
        wakeLockHeld = false
        thermalMonitor = ThermalMonitor(this)
        runner = LiteRtBenchmarkRunner(this)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> cancelBattery()
            ACTION_START -> {
                val commitSha = intent.getStringExtra(EXTRA_COMMIT_SHA)?.takeIf { it.isNotBlank() } ?: UNSUPPLIED_SENTINEL
                val parentTrace = intent.getStringExtra(EXTRA_PARENT_TRACE_SHA256)?.takeIf { it.isNotBlank() } ?: UNSUPPLIED_SENTINEL
                startBattery(commitSha, parentTrace)
            }
        }
        return START_NOT_STICKY
    }

    fun attachFrameMetricsProvider(provider: () -> FrameMetricsSnapshot) {
        frameMetricsProvider = provider
    }

    fun startBattery(
        commitSha: String = UNSUPPLIED_SENTINEL,
        parentTraceSha256: String = UNSUPPLIED_SENTINEL,
    ) {
        if (pipelineJob?.isActive == true) return
        val runToken = ++activeRunToken
        startForeground(NOTIFICATION_ID, buildNotification("Starting certification battery", 0))
        if (!wakeLock.isHeld) {
            wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
        }
        wakeLockHeld = wakeLock.isHeld
        thermalMonitor.start()

        pipelineJob = serviceScope.launch {
            try {
                // Stage 1: Thermal baseline
                updateState(
                    running = true,
                    stage = BenchmarkStage.STAGE_1_THERMAL_BASELINE,
                    progress = 0.05f,
                    statusLine = "Stage 1/4: Sampling thermal baseline",
                )
                delay(BASELINE_SAMPLE_MS)
                val baselineThermal = thermalMonitor.snapshot()
                updateState(
                    progress = 0.15f,
                    thermalSummary = baselineThermal,
                    statusLine = "Stage 1/4 complete: ${baselineThermal.current.name}",
                )

                // Stage 2: Frame metrics snapshot
                updateState(
                    stage = BenchmarkStage.STAGE_2_FRAME_METRICS,
                    progress = 0.20f,
                    statusLine = "Stage 2/4: Reading 60fps frame metrics",
                )
                val framesSnapshot = frameMetricsProvider()
                updateState(
                    progress = 0.30f,
                    frameMetrics = framesSnapshot,
                    statusLine = "Stage 2/4 complete: p99=${framesSnapshot.p99Us}us dropped=${framesSnapshot.droppedFrames}",
                )

                // Stage 3: LiteRT-LM 15-min soak (or synthetic fallback)
                updateState(
                    stage = BenchmarkStage.STAGE_3_LITERT_SOAK,
                    progress = 0.32f,
                    statusLine = "Stage 3/4: Running in-process soak loop",
                )
                val soakResult = runner.runSoak(
                    isThermalAbort = { thermalMonitor.isCriticalOrAbove() },
                    onProgress = { frac, mode, iterations ->
                        val totalProgress = 0.32f + (frac * 0.58f)
                        val pct = (totalProgress * 100f).toInt().coerceIn(0, 99)
                        val line = "Stage 3/4: $mode · iters=$iterations"
                        updateState(
                            progress = totalProgress,
                            activeMode = mode,
                            thermalSummary = thermalMonitor.snapshot(),
                            frameMetrics = frameMetricsProvider(),
                            statusLine = line,
                        )
                        notificationManager.notify(NOTIFICATION_ID, buildNotification(line, pct))
                    },
                )

                // Stage 4: Hardware-backed receipt signing
                updateState(
                    stage = BenchmarkStage.STAGE_4_RECEIPT_SIGN,
                    progress = 0.92f,
                    activeMode = soakResult.mode,
                    thermalSummary = thermalMonitor.snapshot(),
                    frameMetrics = frameMetricsProvider(),
                    statusLine = "Stage 4/4: Signing canonical v2.2 receipt",
                )
                val finalThermal = thermalMonitor.snapshot()
                val finalFrames = frameMetricsProvider()
                val signed = signer.buildAndSign(
                    commitSha = commitSha,
                    parentTraceSha256 = parentTraceSha256,
                    thermal = finalThermal,
                    frames = finalFrames,
                    soak = soakResult,
                )

                updateState(
                    running = false,
                    stage = BenchmarkStage.COMPLETE,
                    progress = 1.0f,
                    activeMode = soakResult.mode,
                    thermalSummary = finalThermal,
                    frameMetrics = finalFrames,
                    signedReceipt = signed,
                    completedAtMs = System.currentTimeMillis(),
                    statusLine = "Complete · HOLD pending S4_AUDITOR review",
                )
                notificationManager.notify(
                    NOTIFICATION_ID,
                    buildNotification("Certification battery complete (HOLD)", 100),
                )
            } catch (_: CancellationException) {
                updateState(
                    running = false,
                    stage = BenchmarkStage.IDLE,
                    progress = 0f,
                    statusLine = "Cancelled by user",
                )
            } finally {
                if (activeRunToken == runToken) {
                    thermalMonitor.stop()
                    if (wakeLock.isHeld) {
                        wakeLock.release()
                    }
                    wakeLockHeld = wakeLock.isHeld
                    stopForeground(STOP_FOREGROUND_DETACH)
                }
            }
        }
    }

    fun cancelBattery() {
        pipelineJob?.cancel()
        pipelineJob = null
    }

    override fun onDestroy() {
        cancelBattery()
        thermalMonitor.stop()
        if (wakeLock.isHeld) {
            wakeLock.release()
        }
        wakeLockHeld = wakeLock.isHeld
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun updateState(
        running: Boolean = _state.value.running,
        stage: BenchmarkStage = _state.value.stage,
        progress: Float = _state.value.progress,
        statusLine: String = _state.value.statusLine,
        activeMode: String = _state.value.activeMode,
        thermalSummary: ThermalSummary = _state.value.thermalSummary,
        frameMetrics: FrameMetricsSnapshot = _state.value.frameMetrics,
        signedReceipt: SignedBenchmarkReceipt? = _state.value.signedReceipt,
        completedAtMs: Long = _state.value.completedAtMs,
    ) {
        _state.value = BenchmarkUiState(
            running = running,
            stage = stage,
            progress = progress,
            statusLine = statusLine,
            activeMode = activeMode,
            thermalSummary = thermalSummary,
            frameMetrics = frameMetrics,
            signedReceipt = signedReceipt,
            completedAtMs = completedAtMs,
        )
    }

    private fun ensureChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Autonomous Benchmark",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Tracks offline 4-stage Lattice Edge benchmark execution"
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String, progressPercent: Int): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Lattice Edge Certification")
            .setContentText(text)
            .setOngoing(progressPercent in 0..99)
            .setOnlyAlertOnce(true)
            .setProgress(100, progressPercent.coerceIn(0, 100), false)
            .build()

    companion object {
        const val ACTION_START = "dev.lattice.edge.harness.action.START"
        const val ACTION_STOP = "dev.lattice.edge.harness.action.STOP"
        const val EXTRA_COMMIT_SHA = "commit_sha"
        const val EXTRA_PARENT_TRACE_SHA256 = "parent_trace_sha256"

        private const val CHANNEL_ID = "lattice_autonomous_benchmark"
        private const val NOTIFICATION_ID = 4401
        private const val BASELINE_SAMPLE_MS = 1_500L
        private const val WAKE_LOCK_TIMEOUT_MS = 20L * 60L * 1000L

        const val UNSUPPLIED_SENTINEL = "UNSUPPLIED"

        /** Read-only wake-lock state: null until service initializes, true/false thereafter. */
        @Volatile
        @JvmStatic
        var wakeLockHeld: Boolean? = null
            private set
    }
}
