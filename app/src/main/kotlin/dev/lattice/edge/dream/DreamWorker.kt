package dev.lattice.edge.dream

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.net.ConnectivityManager
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.lattice.edge.AppGraph
import dev.lattice.edge.engine.OwuiEphemeral
import dev.lattice.edge.graph
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.service.Notifications
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * One dream run (brief section 4): nightly as periodic work, "Dream now" as one-time work. Runs as a
 * foreground worker with a Cancel action, because a model pass can outlast the background window.
 * Foreground service type dataSync, the type the app already declares for WorkManager's
 * SystemForegroundService (the model download uses it too): Android 14+ requires a type on every
 * long-running worker, declared in the manifest and passed at runtime; a run is capped at 60 minutes,
 * far below dataSync's 6 hours per day on Android 15+.
 */
class DreamWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo = info("Starting")

    private fun info(text: String) = ForegroundInfo(
        Notifications.ID_DREAM,
        Notifications.dream(applicationContext, text, WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
    )

    override suspend fun doWork(): Result {
        val graph = applicationContext.graph
        val trigger = inputData.getString(KEY_TRIGGER) ?: DreamTrigger.NIGHTLY
        val s = graph.settings.dreamSettings()
        if (s.mode == DreamMode.OFF || (trigger == DreamTrigger.NIGHTLY && s.mode != DreamMode.NIGHTLY)) return Result.success()

        val engineName = if (s.engine == DreamEngineChoice.OPEN_WEBUI) EngineId.OWUI.name else EngineId.GEMMA.name
        val decision = DreamEngineGate.decide(engineFacts(graph, s))
        if (decision is DreamEngineDecision.Refuse) {
            // Every refusal leaves a journal row, so Settings shows why nothing happened (review MAJOR 4).
            graph.dreamRunner.refuse(trigger, engineName, decision.reason.name)
            graph.debugLog.add("dream", detail = "refused: " + decision.reason.name.lowercase())
            return Result.success()
        }
        val run = decision as DreamEngineDecision.Run
        val job = currentCoroutineContext().job
        graph.dreamLease.tryAcquire(job, run.engine)?.let { refusal ->
            graph.debugLog.add("dream", detail = "waiting: " + refusal.name.lowercase())
            // A nightly run tries again later (backoff of at least 10 minutes); a manual one is journalled
            // as REFUSED with the reason, and Settings shows it.
            val busy = refusal == DreamRefusal.CHAT_STREAMING || refusal == DreamRefusal.RECENT_CHAT
            if (busy && trigger == DreamTrigger.NIGHTLY) return Result.retry()
            graph.dreamRunner.refuse(trigger, run.engine.name, refusal.name)
            return Result.success()
        }
        val gemmaWasLoaded = graph.gemma.isLoaded
        try {
            Notifications.ensureChannels(applicationContext)
            // Android 12+ can refuse a foreground start from the background; the run then goes on
            // without the notification, inside the normal worker window (review MINOR 2).
            runCatching { setForeground(info(if (run.cloud) "Tidying memory on Open WebUI" else "Tidying memory on this phone")) }
                .onFailure { graph.debugLog.add("dream", detail = "no foreground: " + it.javaClass.simpleName) }
            val engine = if (run.engine == EngineId.GEMMA) graph.gemma else graph.dreamOwui
            val reason = { if (Build.VERSION.SDK_INT >= 31) cancelReason(stopReason) else "cancelled" }
            val report = if (run.cloud) {
                // Ephemeral: no Open WebUI chat record is created for a dream.
                withContext(OwuiEphemeral) {
                    graph.dreamRunner.run(engine, true, s, trigger, constraintsMet = true, cancelReason = reason) { graph.dreamLease.wasPreempted(job) }
                }
            } else {
                graph.dreamRunner.run(engine, false, s, trigger, constraintsMet = true, cancelReason = reason) { graph.dreamLease.wasPreempted(job) }
            }
            // Counts only, never text.
            graph.debugLog.add("dream", detail = "${report.outcome.lowercase()}: ${report.proposals} proposals")
        } finally {
            val preempted = graph.dreamLease.wasPreempted(job)
            graph.dreamLease.release(job)
            // Release Gemma only when this dream loaded it and no chat took it over (brief section 8).
            if (run.engine == EngineId.GEMMA && !gemmaWasLoaded && !preempted && graph.gemma.isLoaded) {
                withContext(NonCancellable) { runCatching { graph.gemma.release() } }
            }
        }
        return Result.success()
    }

    companion object {
        const val KEY_TRIGGER = "trigger"
        const val UNIQUE_NIGHTLY = "dream-nightly"
        const val UNIQUE_NOW = "dream-now"
        /** Nightly retries wait at least this long, doubling, so they never spin against the 10-minute quiet rule. */
        const val RETRY_BACKOFF_MINUTES = 10L

        /** The journal reason of a cancel that was not a chat preemption. */
        fun cancelReason(stopReason: Int): String = when (stopReason) {
            WorkInfo.STOP_REASON_CANCELLED_BY_APP -> "cancelled_by_user"
            else -> "system_stop_$stopReason"
        }

        suspend fun engineFacts(graph: AppGraph, s: DreamSettings): DreamEngineFacts {
            val choice = graph.settings.snapshot().choice
            val picked = (choice as? ModelChoice.Local)?.engine?.takeIf { it == EngineId.GEMMA || it == EngineId.GGUF }
            val owui = s.engine == DreamEngineChoice.OPEN_WEBUI
            return DreamEngineFacts(
                settings = s,
                activeLocal = graph.coordinator.activeHeavy ?: picked,
                gemmaInstalled = !owui && runCatching { graph.gemma.available() }.getOrDefault(false),
                unmetered = owui && unmetered(graph),
                owuiHealthy = owui && s.allowOpenWebUi && runCatching { graph.dreamOwui.available() }.getOrDefault(false),
            )
        }

        private fun unmetered(graph: AppGraph): Boolean {
            val cm = graph.app.getSystemService(ConnectivityManager::class.java) ?: return false
            return cm.activeNetwork != null && !cm.isActiveNetworkMetered
        }

        fun constraints(s: DreamSettings, manual: Boolean): Constraints = Constraints.Builder()
            .setRequiresCharging(!manual && s.requireCharging)
            .setRequiresDeviceIdle(!manual && s.requireIdle)
            .setRequiredNetworkType(if (s.engine == DreamEngineChoice.OPEN_WEBUI) NetworkType.UNMETERED else NetworkType.NOT_REQUIRED)
            .build()

        /** Schedules or cancels the nightly run for [s]; called whenever the Learning settings change. */
        fun schedule(ctx: Context, s: DreamSettings) {
            val wm = WorkManager.getInstance(ctx)
            if (s.mode != DreamMode.NIGHTLY) {
                wm.cancelUniqueWork(UNIQUE_NIGHTLY)
                return
            }
            val now = System.currentTimeMillis()
            val req = PeriodicWorkRequestBuilder<DreamWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(DreamSchedule.delayToNight(now, TimeZone.getDefault().getOffset(now).toLong()), TimeUnit.MILLISECONDS)
                .setConstraints(constraints(s, manual = false))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
                .setInputData(workDataOf(KEY_TRIGGER to DreamTrigger.NIGHTLY))
                .build()
            wm.enqueueUniquePeriodicWork(UNIQUE_NIGHTLY, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        /** "Dream now": one run, without the charging and idle conditions. */
        fun dreamNow(ctx: Context, s: DreamSettings) {
            val req = OneTimeWorkRequestBuilder<DreamWorker>()
                .setConstraints(constraints(s, manual = true))
                .setInputData(workDataOf(KEY_TRIGGER to DreamTrigger.MANUAL))
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(UNIQUE_NOW, ExistingWorkPolicy.KEEP, req)
        }
    }
}
