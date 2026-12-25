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
import dev.lattice.edge.avatar.AvatarSignal
import dev.lattice.edge.avatar.AvatarMode
import dev.lattice.edge.avatar.CompanionName
import dev.lattice.edge.avatar.DockEdge
import dev.lattice.edge.data.ThemeMode
import dev.lattice.edge.graph
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.overlay.AvatarOverlay
import dev.lattice.edge.overlay.CallWatcher
import dev.lattice.edge.tts.PlaybackState
import android.content.res.Configuration
import dev.lattice.edge.widget.LatticeWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * specialUse foreground service: keeps the process (and the loaded Gemma engine) alive and
 * answers inline replies from its notification through the same router as the app.
 */
class AssistantService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** Window work for the avatar overlay must happen on the main thread. */
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var overlay: AvatarOverlay? = null
    private var callWatcher: CallWatcher? = null
    /** Notification body and whether Val is shown, so the Hide/Show Val action stays current. */
    @Volatile private var lastText = "Ready. Reply here to ask."
    @Volatile private var valShown: Boolean? = null
    @Volatile private var companionName = CompanionName.DEFAULT

    private fun notifyAssistant(text: String = lastText) {
        lastText = text
        getSystemService(NotificationManager::class.java)
            .notify(Notifications.ID_ASSISTANT, Notifications.assistant(this, text, valShown, companionName))
    }

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
        // When the app screen is not visible (notification reply or Val overlay), confirmations post here.
        graph.broker.setExternalConfirmationAvailable(true)
        scope.launch {
            combine(graph.broker.queuedRequests, graph.broker.uiShown) { requests, uiShown ->
                requests.firstOrNull()?.takeIf { !uiShown }
            }.distinctUntilChanged().collect { req ->
                if (req == null) Notifications.cancelConfirmation(this@AssistantService)
                else Notifications.showConfirmation(this@AssistantService, req.id, req.tool, req.summary)
            }
        }
        ServiceCompat.startForeground(
            this, Notifications.ID_ASSISTANT,
            Notifications.assistant(this, "Ready. Reply here to ask."),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        _running.value = true
        graph.appScope.launch { LatticeWidget.refresh(this@AssistantService) }
        scope.launch {
            // Warming loads the LiteRT-LM model, which unloads GGUF (EngineCoordinator.prepareFor),
            // so only warm it when it is the engine the user will get: Auto or a Local LiteRT-LM pick.
            val choice = runCatching { graph.settings.snapshot().choice }.getOrNull()
            if (choice == ModelChoice.Auto || choice == ModelChoice.Local(EngineId.GEMMA)) graph.gemma.warmUp()
        }
        startAvatarOverlay()
    }

    /** Shows or hides Val's bubble as the setting changes, and mirrors chat activity into her pose. */
    private fun startAvatarOverlay() {
        val ov = AvatarOverlay(this, mainScope).also { overlay = it }
        mainScope.launch {
            graph.settings.flow.map { OverlayLook(it.avatarOverlay, it.themeMode, it.companionName, it.avatarSizeDp, it.avatarMode) }
                .distinctUntilChanged()
                .collect { look ->
                    ov.setTheme(look.theme)
                    ov.setName(look.name)
                    ov.setSize(look.sizeDp)
                    ov.setAvatarMode(look.avatarMode)
                    val renamed = look.name != companionName
                    companionName = look.name
                    applyOverlay(look.on)
                    // applyOverlay re-posts only when shown/hidden flips; a rename alone needs it too.
                    if (renamed && valShown != null) notifyAssistant()
                }
        }
        mainScope.launch {
            var wasBusy = false
            graph.chat.streaming.collect { s ->
                val busy = s != null
                if (busy && !wasBusy) ov.signal(AvatarSignal.Busy)
                wasBusy = busy
            }
        }
        // Every finished turn (app, notification or overlay) says whether it failed.
        mainScope.launch { graph.chat.finished.collect { failed -> ov.signal(AvatarSignal.Replied(failed)) } }
        // Read-aloud (#112, D5): she talks while any reply is being spoken.
        mainScope.launch {
            graph.speech.state.map { it is PlaybackState.Speaking }.distinctUntilChanged()
                .collect { on -> ov.signal(AvatarSignal.Speaking(on)) }
        }
    }

    /** The settings the overlay follows; a change in any of them re-applies it. */
    private data class OverlayLook(val on: Boolean, val theme: ThemeMode, val name: String, val sizeDp: Int, val avatarMode: AvatarMode)

    private suspend fun applyOverlay(on: Boolean) {
        val ov = overlay ?: return
        if (on) {
            if (!ov.isShowing) {
                val s = graph.settings.flow.first()
                ov.show(DockEdge.fromStored(s.avatarEdge), s.avatarY)
            }
        } else {
            ov.hide()
        }
        // Calls hide Val; watch only while she is up.
        if (ov.isShowing) {
            if (callWatcher == null) callWatcher = CallWatcher(this).also { it.start() }
        } else {
            callWatcher?.stop(); callWatcher = null
        }
        if (valShown != on) { valShown = on; notifyAssistant() }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.onConfigurationChanged(newConfig)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                scope.launch { graph.settings.setServiceEnabled(false) }
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_OVERLAY -> mainScope.launch {
                overlay?.reloadAtlas()
                // The phone-state grant may have changed: rebuild the call watcher.
                callWatcher?.stop(); callWatcher = null
                applyOverlay(graph.settings.flow.first().avatarOverlay)
            }
            ACTION_TOGGLE_VAL -> graph.appScope.launch {
                val s = graph.settings.snapshot()
                graph.settings.setAvatarOverlay(!s.avatarOverlay)
            }
            ACTION_CONFIRM -> {
                val id = intent.getLongExtra(Notifications.EXTRA_CONFIRM_ID, -1L)
                val allow = intent.getBooleanExtra(Notifications.EXTRA_CONFIRM_ALLOW, false)
                if (id > 0L) graph.broker.answer(id, allow)
                Notifications.cancelConfirmation(this)
            }
            ACTION_REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notifications.KEY_REPLY)?.toString()
                if (!text.isNullOrBlank()) answer(text.trim())
            }
        }
        return START_STICKY
    }

    private fun answer(text: String) {
        notifyAssistant("You: $text\n\nThinking...")
        scope.launch {
            // With auto-speak on, the answer is read sentence by sentence as it streams (#126).
            val answer = graph.speech.sendSpoken(graph.chat.streaming) { graph.chat.send(text) }
            notifyAssistant("You: $text\n\n${answer.preview(1_500)}")
        }
    }

    override fun onDestroy() {
        graph.broker.setExternalConfirmationAvailable(false)
        Notifications.cancelConfirmation(this)
        graph.speech.stopAll()
        callWatcher?.stop(); callWatcher = null
        overlay?.hide()
        overlay = null
        mainScope.cancel()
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
        const val ACTION_REFRESH_OVERLAY = "dev.lattice.edge.action.REFRESH_OVERLAY"
        const val ACTION_TOGGLE_VAL = "dev.lattice.edge.action.TOGGLE_VAL"
        const val ACTION_CONFIRM = "dev.lattice.edge.action.CONFIRM"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        /** May throw ForegroundServiceStartNotAllowedException when called from the background. */
        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, AssistantService::class.java))
        }

        /** Re-checks the overlay grant and setting and reloads the avatar atlas. No-op when stopped. */
        fun refreshOverlay(ctx: Context) {
            if (!_running.value) return
            runCatching { ctx.startService(Intent(ctx, AssistantService::class.java).setAction(ACTION_REFRESH_OVERLAY)) }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, AssistantService::class.java))
        }
    }
}
