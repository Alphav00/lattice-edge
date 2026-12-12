package dev.lattice.edge.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import dev.lattice.edge.R
import dev.lattice.edge.avatar.CompanionName
import dev.lattice.edge.horus.ApprovalRequest
import dev.lattice.edge.ui.MainActivity

object Notifications {
    const val CH_ASSISTANT = "assistant"
    const val CH_DOWNLOAD = "download"
    const val CH_ALERTS = "alerts"
    const val ID_ASSISTANT = 1
    const val ID_DOWNLOAD = 2
    const val ID_TAP_TO_START = 3
    const val CH_DREAM = "dream"
    const val ID_DREAM = 4
    const val CH_APPROVALS = "horus_approvals"
    private const val ID_APPROVAL_BASE = 1000
    const val KEY_REPLY = "reply_text"

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(
            listOf(
                NotificationChannel(CH_ASSISTANT, "Assistant", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(CH_DOWNLOAD, "Model download", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(CH_ALERTS, "Alerts", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(CH_DREAM, "Dreaming", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(CH_APPROVALS, "Horus Approvals", NotificationManager.IMPORTANCE_HIGH),
            ),
        )
    }

    private fun openApp(ctx: Context, startService: Boolean = false): PendingIntent =
        PendingIntent.getActivity(
            ctx, if (startService) 11 else 10,
            Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_START_SERVICE, startService),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    /** The persistent assistant notification with an inline reply box. */
    fun assistant(ctx: Context, text: String, valShown: Boolean? = null, name: String = CompanionName.DEFAULT): Notification {
        val remoteInput = RemoteInput.Builder(KEY_REPLY).setLabel("Ask Lattice Edge").build()
        // RemoteInput needs a MUTABLE PendingIntent; the intent is explicit, as Android 14+ requires.
        val replyPi = PendingIntent.getService(
            ctx, 1,
            Intent(ctx, AssistantService::class.java).setAction(AssistantService.ACTION_REPLY),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopPi = PendingIntent.getService(
            ctx, 2,
            Intent(ctx, AssistantService::class.java).setAction(AssistantService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val reply = NotificationCompat.Action.Builder(R.drawable.ic_stat_edge, "Ask", replyPi)
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(false)
            .build()
        return NotificationCompat.Builder(ctx, CH_ASSISTANT)
            .setSmallIcon(R.drawable.ic_stat_edge)
            .setContentTitle("Lattice Edge")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(ctx))
            .addAction(reply)
            .apply {
                // Kill switch for the overlay, right in the shade: Hide <name> / Show <name> (#108).
                if (valShown != null) {
                    val togglePi = PendingIntent.getService(
                        ctx, 3,
                        Intent(ctx, AssistantService::class.java).setAction(AssistantService.ACTION_TOGGLE_VAL),
                        PendingIntent.FLAG_IMMUTABLE,
                    )
                    addAction(R.drawable.ic_stat_edge, if (valShown) "Hide $name" else "Show $name", togglePi)
                }
            }
            .addAction(R.drawable.ic_stat_edge, "Stop", stopPi)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    fun download(ctx: Context, text: String, progress: Int?): Notification =
        NotificationCompat.Builder(ctx, CH_DOWNLOAD)
            .setSmallIcon(R.drawable.ic_stat_edge)
            .setContentTitle("LiteRT-LM model download")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress ?: 0, progress == null)
            .build()

    /** The dream worker's foreground notification; [cancel] is WorkManager's cancel intent for the run. */
    fun dream(ctx: Context, text: String, cancel: PendingIntent): Notification =
        NotificationCompat.Builder(ctx, CH_DREAM)
            .setSmallIcon(R.drawable.ic_stat_edge)
            .setContentTitle("Dreaming")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .addAction(0, "Cancel", cancel)
            .build()

    /** Shown when Android refuses to start the service from boot (unverified on Android 15+). */
    fun tapToStart(ctx: Context) {
        ensureChannels(ctx)
        val n = NotificationCompat.Builder(ctx, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_edge)
            .setContentTitle("Tap to start Lattice Edge")
            .setContentText("Android did not let the assistant start after reboot.")
            .setContentIntent(openApp(ctx, startService = true))
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(ID_TAP_TO_START, n) } // SecurityException if notifications denied
    }

    /** High-visibility approval notification with Approve / Deny actions routed to [AssistantService]. */
    fun notifyApproval(ctx: Context, req: ApprovalRequest) {
        ensureChannels(ctx)
        val notifId = ID_APPROVAL_BASE + (req.id.hashCode() and 0x0FFF)
        val approvePi = PendingIntent.getService(
            ctx,
            notifId * 2,
            Intent(ctx, AssistantService::class.java)
                .setAction(AssistantService.ACTION_APPROVAL_APPROVE)
                .putExtra(AssistantService.EXTRA_APPROVAL_ID, req.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val denyPi = PendingIntent.getService(
            ctx,
            notifId * 2 + 1,
            Intent(ctx, AssistantService::class.java)
                .setAction(AssistantService.ACTION_APPROVAL_DENY)
                .putExtra(AssistantService.EXTRA_APPROVAL_ID, req.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = "Horus Approval: ${req.repo} #${req.prNumber}"
        val body = "${req.requesterSeat} (${req.sha256x12}): ${req.summary}"
        val n = NotificationCompat.Builder(ctx, CH_APPROVALS)
            .setSmallIcon(R.drawable.ic_stat_edge)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openApp(ctx, startService = true))
            .addAction(0, "Approve", approvePi)
            .addAction(0, "Deny", denyPi)
            .setAutoCancel(false)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(notifId, n) }
    }

    fun cancelApproval(ctx: Context, id: String) {
        val notifId = ID_APPROVAL_BASE + (id.hashCode() and 0x0FFF)
        runCatching { NotificationManagerCompat.from(ctx).cancel(notifId) }
    }
}
