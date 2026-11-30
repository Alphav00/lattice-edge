package dev.lattice.edge.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.RemoteInput
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.lattice.edge.graph
import dev.lattice.edge.widget.LatticeWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * specialUse foreground service: keeps the process (and the loaded Gemma engine) alive and
 * answers inline replies from its notification through the same router as the app.
 */
class AssistantService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
        ServiceCompat.startForeground(
            this, Notifications.ID_ASSISTANT,
            Notifications.assistant(this, "Ready. Reply here to ask."),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        _running.value = true
        graph.appScope.launch { LatticeWidget.refresh(this@AssistantService) }
        scope.launch { graph.gemma.warmUp() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                scope.launch { graph.settings.setServiceEnabled(false) }
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notifications.KEY_REPLY)?.toString()
                if (!text.isNullOrBlank()) answer(text.trim())
            }
        }
        return START_STICKY
    }

    private fun answer(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(Notifications.ID_ASSISTANT, Notifications.assistant(this, "You: $text\n\nThinking..."))
        scope.launch {
            val answer = graph.chat.send(text)
            nm.notify(Notifications.ID_ASSISTANT, Notifications.assistant(this@AssistantService, "You: $text\n\n${answer.preview(1_500)}"))
        }
    }

    override fun onDestroy() {
        _running.value = false
        val app = applicationContext
        graph.appScope.launch { LatticeWidget.refresh(app) }
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_REPLY = "dev.lattice.edge.action.REPLY"
        const val ACTION_STOP = "dev.lattice.edge.action.STOP"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        /** May throw ForegroundServiceStartNotAllowedException when called from the background. */
        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, AssistantService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, AssistantService::class.java))
        }
    }
}
