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
import dev.lattice.edge.horus.ApprovalRequest
import dev.lattice.edge.horus.ApprovalState
import dev.lattice.edge.horus.CockpitPrefs
import dev.lattice.edge.horus.DeviceHorusKey
import dev.lattice.edge.horus.HorusApprovalClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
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
    private val approvalClient by lazy { HorusApprovalClient() }
    private val deviceKey by lazy { DeviceHorusKey(applicationContext) }
    private val cockpitPrefs by lazy { CockpitPrefs(applicationContext) }
    private val notifiedApprovalIds = ConcurrentHashMap.newKeySet<String>()
    private val decidedApprovalIds = ConcurrentHashMap.newKeySet<String>()
    private val pendingApprovals = MutableStateFlow<List<ApprovalRequest>>(emptyList())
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
        startHorusApprovalPoller()
    }

    /** Shows or hides Val's bubble as the setting changes, and mirrors chat activity into her pose. */
    private fun startAvatarOverlay() {
        val ov = AvatarOverlay(this, mainScope).also {
            it.setApprovalHandlers(
                onApprove = { id -> submitApprovalDecision(id, ApprovalState.APPROVED) },
                onDeny = { id -> submitApprovalDecision(id, ApprovalState.DENIED) },
            )
            it.setPendingApprovals(pendingApprovals.value)
            overlay = it
        }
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
            ACTION_REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notifications.KEY_REPLY)?.toString()
                if (!text.isNullOrBlank()) answer(text.trim())
            }
            ACTION_APPROVAL_APPROVE -> {
                val id = intent.getStringExtra(EXTRA_APPROVAL_ID)
                if (!id.isNullOrBlank()) submitApprovalDecision(id, ApprovalState.APPROVED)
            }
            ACTION_APPROVAL_DENY -> {
                val id = intent.getStringExtra(EXTRA_APPROVAL_ID)
                if (!id.isNullOrBlank()) submitApprovalDecision(id, ApprovalState.DENIED)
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


    private fun startHorusApprovalPoller() {
        scope.launch {
            while (isActive) {
                val agent = cockpitPrefs.agent
                if (agent.isNotBlank()) {
                    val fresh = runCatching { approvalClient.fetchPending(agent, deviceKey) }.getOrNull()
                    if (fresh != null) {
                        val serverIds = fresh.mapTo(mutableSetOf()) { it.id }
                        decidedApprovalIds.retainAll(serverIds)
                        val visible = fresh.filterNot { it.id in decidedApprovalIds }
                        pendingApprovals.value = visible
                        val activeIds = visible.mapTo(mutableSetOf()) { it.id }
                        notifiedApprovalIds.retainAll(activeIds)
                        for (req in visible) {
                            if (notifiedApprovalIds.add(req.id)) {
                                Notifications.notifyApproval(this@AssistantService, req)
                            }
                        }
                        withContext(Dispatchers.Main.immediate) {
                            overlay?.setPendingApprovals(visible)
                        }
                    }
                }
                delay(APPROVAL_POLL_INTERVAL_MS)
            }
        }
    }

    private fun submitApprovalDecision(id: String, decision: ApprovalState) {
        val agent = cockpitPrefs.agent
        if (agent.isBlank()) return
        mainScope.launch { overlay?.setApprovalBusy(id) }
        scope.launch {
            val res = runCatching { approvalClient.submitDecision(id, decision, agent, deviceKey) }.getOrNull()
            if (res?.accepted == true) {
                decidedApprovalIds.add(id)
                Notifications.cancelApproval(this@AssistantService, id)
                notifiedApprovalIds.remove(id)
                val remaining = pendingApprovals.value.filterNot { it.id == id }
                pendingApprovals.value = remaining
                withContext(Dispatchers.Main.immediate) {
                    overlay?.setPendingApprovals(remaining)
                    overlay?.signal(AvatarSignal.Replied(failed = false))
                }
            }
            withContext(Dispatchers.Main.immediate) {
                overlay?.setApprovalBusy(null)
            }
        }
    }

    companion object {
        const val ACTION_REPLY = "dev.lattice.edge.action.REPLY"
        const val ACTION_STOP = "dev.lattice.edge.action.STOP"
        const val ACTION_REFRESH_OVERLAY = "dev.lattice.edge.action.REFRESH_OVERLAY"
        const val ACTION_TOGGLE_VAL = "dev.lattice.edge.action.TOGGLE_VAL"
        const val ACTION_APPROVAL_APPROVE = "dev.lattice.edge.action.APPROVAL_APPROVE"
        const val ACTION_APPROVAL_DENY = "dev.lattice.edge.action.APPROVAL_DENY"
        const val EXTRA_APPROVAL_ID = "approval_id"
        private const val APPROVAL_POLL_INTERVAL_MS = 30_000L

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
