package dev.lattice.edge.overlay

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.lattice.edge.avatar.AvatarMood
import dev.lattice.edge.avatar.AvatarSignal
import dev.lattice.edge.avatar.CompanionName
import dev.lattice.edge.avatar.DockEdge
import dev.lattice.edge.avatar.DragGate
import dev.lattice.edge.avatar.EdgeDock
import dev.lattice.edge.avatar.FrameClock
import dev.lattice.edge.avatar.OverlayGuard
import dev.lattice.edge.avatar.OverlayMacros
import dev.lattice.edge.gate.GateResult
import dev.lattice.edge.data.ThemeMode
import dev.lattice.edge.graph
import dev.lattice.edge.ime.PromptBuilder
import dev.lattice.edge.ime.Tone
import dev.lattice.edge.tts.SpeechController
import dev.lattice.edge.ui.MainActivity
import dev.lattice.edge.ui.theme.LatticeEdgeTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Floating companion bubble and ask panel (#106, #112, #115, #123). Binds to [OverlayGuard] so it
 * stays off during lock screen or calls, and leaves the IME alone when the user taps an input field.
 */
class AvatarOverlay(private val ctx: Context) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val pm = ctx.getSystemService(PowerManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val screenContext = ScreenContextProvider(ctx)

    private var clock: FrameClock? = null
    private var bubbleView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleOwner: OverlayLifecycleOwner? = null
    private var panelView: View? = null
    private var panelOwner: OverlayLifecycleOwner? = null
    private var guard: OverlayGuard? = null
    private var started = false
    private var screenOff = false
    private var lastOutsideCloseMs = 0L

    private var pose by mutableStateOf(AvatarPose.IDLE)
    private var frame by mutableIntStateOf(0)
    private var atlas by mutableStateOf<AvatarSprite?>(null)
    private var companionName by mutableStateOf(CompanionName.DEFAULT)
    private var panel by mutableStateOf(PanelState())
    private var answerText: String? = null
    private var askJob: Job? = null
    private var screenCloudJob: Job? = null
    private var screenCloudWrite: Job? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            when (i?.action) {
                Intent.ACTION_SCREEN_OFF -> { screenOff = true; syncVisibility() }
                Intent.ACTION_USER_PRESENT, Intent.ACTION_SCREEN_ON -> { screenOff = false; syncVisibility() }
            }
        }
    }

    fun start() {
        if (started) return
        started = true
        screenOff = pm?.isInteractive == false
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(ctx, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        val g = OverlayGuard(
            ctx = ctx,
            isLocked = { isKeyguardLocked() },
            isInCall = { isInCall() },
            onStateChanged = { syncVisibility() },
        )
        guard = g
        g.register()

        val clk = FrameClock(scope) { frame = it }
        clock = clk
        clk.start()

        scope.launch {
            ctx.graph.avatarPose.flow.collect { p ->
                pose = p
                if (p == AvatarPose.TALK || p == AvatarPose.ERROR) {
                    if (panel.busy) finishAskFromPose(p)
                    else if (panelView != null) refreshScreenCloud()
                }
            }
        }
        scope.launch {
            ctx.graph.settings.flow.collect { s ->
                companionName = CompanionName.clean(s.avatarName)
                val want = s.avatarOverlay
                val wasOn = bubbleView != null
                if (!want && wasOn) removeBubble()
                else if (want) syncVisibility()
            }
        }
        scope.launch {
            ctx.graph.avatarAtlas.atlas.collect { loaded ->
                atlas = loaded
            }
        }
        syncVisibility()
    }

    /** Updates the avatar's mood from a user/session signal and maps the resulting mood to its pose. */
    fun signal(s: AvatarSignal) {
        val next = AvatarMood.step(pose.mood, s)
        pose = AvatarPose.fromMood(next, speaking = ctx.graph.speech.state.value.busy)
    }

    /** If the panel is still waiting on a reply when the pose settles, finish it here as a backup. */
    private fun finishAskFromPose(p: AvatarPose) {
        val stream = ctx.graph.chat.streaming.value
        val text = stream?.text?.trim().orEmpty()
        if (p == AvatarPose.ERROR) {
            val reason = text.ifEmpty { "Could not get a reply." }
            panel = panel.copy(busy = false, status = null, answer = reason, answerIsError = true)
            answerText = null
        } else if (text.isNotEmpty()) {
            panel = panel.copy(busy = false, status = null, answer = text.take(MAX_ANSWER), answerIsError = false, input = "", selectedMacro = null)
            answerText = text
            ctx.graph.speech.autoSpeak(SpeechController.OVERLAY_ID, dev.lattice.edge.chat.ChatReply(text, isError = false))
        }
    }

    fun stop() {
        if (!started) return
        started = false
        closePanel()
        removeBubble()
        clock?.stop(); clock = null
        guard?.unregister(); guard = null
        runCatching { ctx.unregisterReceiver(receiver) }
        scope.cancel()
    }

    private fun isKeyguardLocked(): Boolean {
        val km = ctx.getSystemService(android.app.KeyguardManager::class.java)
        return km?.isKeyguardLocked == true
    }

    private fun isInCall(): Boolean {
        val tm = ctx.getSystemService(android.telephony.TelephonyManager::class.java)
        return tm?.callState != android.telephony.TelephonyManager.CALL_STATE_IDLE
    }

    private fun syncVisibility() {
        val allowed = guard?.canShow() == true && !screenOff
        if (!allowed) {
            closePanel()
            removeBubble()
            return
        }
        if (bubbleView == null && ctx.graph.settings.snapshot().avatarOverlay) {
            addBubble()
        }
    }

    private fun addBubble() {
        if (bubbleView != null || !Settings.canDrawOverlays(ctx)) return
        val params = overlayParams(focusable = false).apply {
            val scr = screen()
            val savedX = ctx.graph.settings.snapshot().avatarX
            val savedY = ctx.graph.settings.snapshot().avatarY
            val pos = EdgeDock.clamp(savedX, savedY, scr.w, scr.h, scr.top, scr.bottom, bubblePx())
            x = pos.x; y = pos.y
        }
        val owner = OverlayLifecycleOwner().apply { onCreate() }
        val compose = ComposeView(ctx).apply {
            owner.attachTo(this)
            setContent {
                val themeMode by ctx.graph.settings.flow.collectAsStateSafe()
                LatticeEdgeTheme(themeMode) {
                    AvatarBubble(companionName, pose, frame, atlas, bubbleSizeDp())
                }
            }
        }
        val frameView = BubbleFrame(ctx).apply {
            owner.attachTo(this)
            addView(compose)
            setOnClickListener { onBubbleTap() }
            setOnLongClickListener { openApp(); true }
        }
        if (runCatching { wm.addView(frameView, params) }.isFailure) {
            owner.destroy()
            return
        }
        owner.resume()
        bubbleView = frameView; bubbleParams = params; bubbleOwner = owner
    }

    private fun removeBubble() {
        bubbleView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
        bubbleOwner?.destroy()
        bubbleView = null; bubbleParams = null; bubbleOwner = null
    }

    private fun settle() {
        val p = bubbleParams ?: return
        val v = bubbleView ?: return
        val scr = screen()
        val pos = EdgeDock.snap(p.x, p.y, scr.w, scr.h, scr.top, scr.bottom, bubblePx())
        p.x = pos.x; p.y = pos.y
        runCatching { wm.updateViewLayout(v, p) }
        val edge = EdgeDock.edgeFor(pos.x, pos.y, scr.w, scr.h, bubblePx())
        ctx.graph.appScope.launch { ctx.graph.settings.setAvatarPosition(pos.x, pos.y, edge.name) }
    }

    private fun bubbleSizeDp() = ctx.graph.settings.snapshot().avatarSizeDp.dp
    private fun bubblePx(): Int = (bubbleSizeDp().value * ctx.resources.displayMetrics.density).toInt()

    private fun onBubbleTap() {
        if (panelView != null) { closePanel(); return }
        // A touch outside a TYPE_APPLICATION_OVERLAY window often delivers ACTION_OUTSIDE and then
        // re-delivers the tap to the bubble; ignore a tap right after an outside dismiss.
        if (android.os.SystemClock.elapsedRealtime() - lastOutsideCloseMs < 250L) return
        if (System.currentTimeMillis() - lastOutsideCloseMs < 250L) return
        openPanel()
    }

    private fun openPanel() {
        if (panelView != null || !Settings.canDrawOverlays(ctx)) return
        val scr = screen()
        val maxDp = ((scr.h - scr.top - scr.bottom) * 0.78f / ctx.resources.displayMetrics.density).coerceIn(220f, 560f).dp
        val params = overlayParams(focusable = true).apply {
            width = WindowManager.LayoutParams.MATCH_PARENT
            x = 0
            y = scr.top + (ctx.resources.displayMetrics.density * 24).toInt()
        }
        val owner = OverlayLifecycleOwner().apply { onCreate() }
        val compose = ComposeView(ctx).apply {
            owner.attachTo(this)
            setContent {
                val settings by ctx.graph.settings.flow.collectAsStateSafeSettings()
                val themeMode = settings.themeMode
                val isPrivate = settings.privateMode
                val effectivePanel = if (isPrivate && panel.screenCloud != null) panel.copy(screenCloud = null, screenCloudConfirm = false) else panel
                LatticeEdgeTheme(themeMode) {
                    Box {
                        AvatarPanel(
                            companionName, pose, frame, atlas, effectivePanel, maxHeight = maxDp,
                            onInput = { v ->
                                panel = panel.copy(input = v.take(MAX_INPUT))
                                if (v.isNotBlank()) {
                                    // Barge-in (D2): typing a new question stops read-aloud.
                                    if (ctx.graph.speech.state.value.busy) ctx.graph.speech.stopAll()
                                    signal(AvatarSignal.Typing)
                                }
                            },
                            onAsk = ::ask,
                            onCancel = { askJob?.cancel() },
                            onCopy = ::copyAnswer,
                            onSpeak = ::toggleSpeech,
                            onOpenApp = ::openApp,
                            onHide = { ctx.graph.appScope.launch { ctx.graph.settings.setAvatarOverlay(false) } },
                            onClose = ::closePanel,
                            onMacro = { m -> panel = panel.copy(selectedMacro = m, status = null) },
                            onTone = { t -> panel = panel.copy(tone = t, status = null) },
                            onStructuredJson = { enabled -> panel = panel.copy(structuredJson = enabled, status = null) },
                            onScreenCloud = { on -> if (on) panel = panel.copy(screenCloudConfirm = true) else setScreenCloud(false) },
                            onScreenCloudConfirm = { setScreenCloud(true) },
                            onScreenCloudCancel = { panel = panel.copy(screenCloudConfirm = false) },
                        )
                    }
                }
            }
        }
        val frameView = PanelFrame(ctx, onDismiss = { outside ->
            if (outside) lastOutsideCloseMs = System.currentTimeMillis()
            closePanel()
        }).apply { owner.attachTo(this); addView(compose) }
        if (runCatching { wm.addView(frameView, params) }.isFailure) { owner.destroy(); return }
        owner.resume()
        panelView = frameView; panelOwner = owner
        panel = panel.copy(screenCloud = null, screenCloudConfirm = false)
        refreshScreenCloud()
    }

    /** Reads which app is behind the panel and whether its screen may go to Open WebUI (#123). Package and label only. */
    private fun refreshScreenCloud(waitForWrite: Boolean = true) {
        // The latest refresh wins; one still running for an older panel or app is dropped.
        screenCloudJob?.cancel()
        screenCloudJob = scope.launch {
            // Never from inside the write itself (it would wait for itself).
            if (waitForWrite) screenCloudWrite?.join()
            val row = try { screenContext.cloudRow() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            if (panelView == null) return@launch
            panel = panel.copy(screenCloud = row, screenCloudConfirm = panel.screenCloudConfirm && row != null && !row.allowed && row.hostPackage == panel.screenCloud?.hostPackage)
        }
    }

    /** Stores the per-app SCREEN rule for the app the switch names; Allow on the warning or one tap to turn off. */
    private fun setScreenCloud(allowed: Boolean) {
        val row = panel.screenCloud ?: return
        // The rule write is not tied to the panel: once Allow or Off is tapped it is stored even if the panel closes.
        // A refresh still running could read the rule before this write and show the old state: drop it.
        screenCloudJob?.cancel()
        val previous = screenCloudWrite
        screenCloudWrite = scope.launch {
            // Writes commit in tap order.
            previous?.join()
            val ok = try { withContext(NonCancellable) { screenContext.setCloud(row.hostPackage, allowed) }; true } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
            if (panelView == null) return@launch
            panel = if (ok) panel.copy(screenCloud = row.copy(allowed = allowed), screenCloudConfirm = false)
            else panel.copy(screenCloudConfirm = false, status = "Could not change the screen setting.")
            // Read back what is stored, so the pill never shows a state the rule does not have.
            refreshScreenCloud(waitForWrite = false)
        }
    }

    private fun closePanel() {
        panelView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
        panelOwner?.destroy()
        panelView = null; panelOwner = null
        // Closing the panel stops its answer being read aloud (D2); speech started in the app keeps going.
        ctx.graph.speech.stop(SpeechController.OVERLAY_ID)
        // A finished answer is stale once the panel closes; a running ask keeps going and shows on reopen.
        if (!panel.busy) { panel = panel.copy(answer = null, status = null); answerText = null }
        screenCloudJob?.cancel(); screenCloudJob = null
        panel = panel.copy(screenCloud = null, screenCloudConfirm = false)
    }

    /**
     * Sends through the same chat path as the app and the notification reply (shared history).
     * With a quick-macro chip selected (#115) the expanded prompt must pass the pre-dispatch gate (G1)
     * first; a hard stop shows its code in the status line and nothing is sent. Typed asks are not gated.
     */
    private fun ask() {
        val text = panel.input.trim()
        if (text.isEmpty() || panel.busy) return
        val macro = panel.selectedMacro
        val hasToneOrJson = panel.tone != Tone.NEUTRAL || panel.structuredJson
        val gateId = macro?.name ?: "TONE_ADJUSTMENT"
        val instruction: String? = if (macro == null && !hasToneOrJson) {
            null
        } else if (macro != null) {
            when (val gate = OverlayMacros.expand(macro, text)) {
                is GateResult.HardStop -> {
                    panel = panel.copy(status = OverlayMacros.blockedStatus(gate.failure), answer = null)
                    return
                }
                is GateResult.Pass -> {
                    val base = gate.value.instruction
                    if (hasToneOrJson) {
                        PromptBuilder.system(PromptBuilder.Spec(tone = panel.tone, structuredJson = panel.structuredJson)) + "\n" + base
                    } else {
                        base
                    }
                }
            }
        } else {
            val sysPrompt = PromptBuilder.system(PromptBuilder.Spec(tone = panel.tone, structuredJson = panel.structuredJson))
            when (val gate = dev.lattice.edge.gate.ZeroPlaceholderGate.validatePreDispatch(sysPrompt + "\n\n" + text, gateId)) {
                is dev.lattice.edge.gate.GateResult.HardStop -> {
                    panel = panel.copy(status = OverlayMacros.blockedStatus(gate.failure), answer = null)
                    return
                }
                is dev.lattice.edge.gate.GateResult.Pass -> sysPrompt
            }
        }
        // Barge-in (D2): a new ask silences the last answer.
        ctx.graph.speech.stopAll()
        answerText = null
        val queued = ctx.graph.chat.streaming.value != null
        panel = panel.copy(busy = true, answer = null, answerIsError = false, status = if (queued) "Waiting for the reply already running…" else null)
        signal(AvatarSignal.Busy)
        askJob = scope.launch {
            try {
                // A switch tapped just before Ask is stored first, so this ask reads the rule as shown.
                screenCloudWrite?.join()
                val screen = screenContext.prepare()
                if (screen.status != null) panel = panel.copy(status = screen.status)
                // The app behind may have changed since the panel opened: keep the switch naming the right one.
                if (screen.blocks != null) refreshScreenCloud()
                val reply = ctx.graph.chat.send(text, systemExtra = instruction, screen = screen.blocks)
                // Keep the question and macro on failure so it can be retried without retyping;
                // on success clear both, so the next ask is not silently gated with the old macro.
                panel = panel.copy(
                    busy = false, status = null, answer = reply.preview(MAX_ANSWER), answerIsError = reply.isError,
                    input = if (reply.isError) panel.input else "",
                    selectedMacro = if (reply.isError) panel.selectedMacro else null,
                )
                // Only a real reply can be read aloud; an error row keeps no speakable text.
                answerText = if (reply.isError) null else reply.content
                // Off unless the user turned on auto-speak (D1).
                ctx.graph.speech.autoSpeak(SpeechController.OVERLAY_ID, reply)
                // The pose (talk or error) comes from ChatRepository.finished via the service.
            } catch (e: CancellationException) {
                panel = panel.copy(busy = false, status = "Cancelled.", answer = null)
                throw e
            } catch (e: Exception) {
                panel = panel.copy(busy = false, status = null, answer = "Could not answer: ${e.message ?: e.javaClass.simpleName}", answerIsError = true)
                signal(AvatarSignal.Replied(failed = true))
            }
        }
    }

    /** Speak/Stop pill: reads the whole answer (not just the preview), or stops it. */
    private fun toggleSpeech() {
        if (panel.answerIsError) return
        val a = answerText ?: return
        ctx.graph.speech.toggle(SpeechController.OVERLAY_ID, a)
    }

    private fun copyAnswer() {
        val a = panel.answer ?: return
        ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(companionName, a))
        signal(AvatarSignal.Kept)
    }

    private fun openApp() {
        closePanel()
        val i = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        runCatching { ctx.startActivity(i) }
    }

    private fun overlayParams(focusable: Boolean) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        // Touches outside the bubble/panel go to the app underneath. The bubble never takes focus,
        // so the keyboard in the app below stays up; the panel takes focus only for its text field.
        (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private data class Screen(val w: Int, val h: Int, val top: Int, val bottom: Int)
    private var lastScreen: Screen? = null

    private fun screen(): Screen {
        val m = wm.currentWindowMetrics
        val ins = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        return Screen(m.bounds.width(), m.bounds.height(), ins.top, ins.bottom).also { lastScreen = it }
    }

    /**
     * The bubble's root: one accessible button. Handles touch itself with raw screen coordinates so
     * the window moving under the finger does not feed back into the drag, and so tap vs drag is
     * decided by the system touch slop ([DragGate]).
     */
    @SuppressLint("ViewConstructor")
    private inner class BubbleFrame(c: Context) : FrameLayout(c) {
        private val gate = DragGate(ViewConfiguration.get(c).scaledTouchSlop.toFloat())
        private var startX = 0
        private var startY = 0
        private var longPressed = false
        private val longPress = Runnable { longPressed = true; performLongClick() }

        init {
            isClickable = true
            isLongClickable = true
            isFocusable = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

        @SuppressLint("ClickableViewAccessibility")
        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            val p = bubbleParams ?: return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    gate.down(e.rawX, e.rawY)
                    startX = p.x; startY = p.y
                    longPressed = false
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> if (gate.move(e.rawX, e.rawY)) {
                    removeCallbacks(longPress)
                    p.x = startX + gate.offsetX(e.rawX)
                    p.y = startY + gate.offsetY(e.rawY)
                    runCatching { wm.updateViewLayout(this, p) }
                }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(longPress)
                    when {
                        gate.dragging -> settle()
                        !longPressed -> performClick()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPress)
                    if (gate.dragging) settle()
                }
            }
            return true
        }

        override fun performClick(): Boolean { super.performClick(); onTap(); return true }
        override fun performLongClick(): Boolean { super.performLongClick(); openApp(); return true }
    }

    /** The panel's root: Back and a touch outside the panel both close it. */
    @SuppressLint("ViewConstructor")
    private class PanelFrame(c: Context, private val onDismiss: (outside: Boolean) -> Unit) : FrameLayout(c) {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP) onDismiss(false)
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) { onDismiss(true); return true }
            return super.dispatchTouchEvent(e)
        }
    }

    companion object {
        const val MAX_INPUT = 2_000
        const val MAX_ANSWER = 1_500

        /** Settings screen where the user grants "draw over other apps" for this package. */
        fun permissionIntent(ctx: Context): Intent =
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + ctx.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** Accessibility settings, where the user turns on the companion's screen guard. */
        fun accessibilityIntent(): Intent =
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
