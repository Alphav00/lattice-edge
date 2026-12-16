package dev.lattice.edge.overlay

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.lattice.edge.avatar.AvatarMode
import dev.lattice.edge.avatar.AvatarMood
import dev.lattice.edge.avatar.AvatarMotion
import dev.lattice.edge.avatar.AvatarPose
import dev.lattice.edge.avatar.AvatarSignal
import dev.lattice.edge.avatar.AskEngineWatch
import dev.lattice.edge.avatar.CompanionName
import dev.lattice.edge.avatar.CompanionSound
import dev.lattice.edge.avatar.CompanionSounds
import dev.lattice.edge.avatar.DockEdge
import dev.lattice.edge.avatar.DragGate
import dev.lattice.edge.avatar.EdgeDock
import dev.lattice.edge.avatar.FeedbackLedger
import dev.lattice.edge.avatar.FrameClock
import dev.lattice.edge.avatar.OverlayGuard
import dev.lattice.edge.voice.AppPresence
import dev.lattice.edge.avatar.OverlayMacros
import dev.lattice.edge.avatar.Roam
import dev.lattice.edge.avatar.RoamTrail
import dev.lattice.edge.avatar.RouteTag
import dev.lattice.edge.data.ThemeMode
import dev.lattice.edge.gate.GateResult
import dev.lattice.edge.gate.ZeroPlaceholderGate
import dev.lattice.edge.graph
import dev.lattice.edge.ime.Macro
import dev.lattice.edge.ime.PromptBuilder
import dev.lattice.edge.ime.Tone
import dev.lattice.edge.tts.SpeechController
import dev.lattice.edge.ui.MainActivity
import dev.lattice.edge.ui.theme.InstrumentMood
import dev.lattice.edge.ui.theme.LatticeEdgeTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * The companion everywhere ("Val" until renamed, #108): a floating avatar bubble drawn over other apps (TYPE_APPLICATION_OVERLAY) by
 * [dev.lattice.edge.service.AssistantService]. Tap opens the ask panel, drag (past touch slop) moves
 * the bubble and snaps it to the nearest edge, long-press opens the app. TalkBack gets the same tap
 * and long-press as button actions. All calls must be on the main thread.
 *
 * Without the "draw over other apps" grant nothing is added: [show] returns false. While
 * [ScreenGuard] reports a call, a focused password field or full-screen video, the windows are hidden.
 */
class AvatarOverlay(private val ctx: Context, private val scope: CoroutineScope) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val pm = ctx.getSystemService(PowerManager::class.java)
    private val atlasStore = AvatarAtlasStore(ctx)
    private val soundPlayer = CompanionSoundPlayer(ctx)
    private val mood = AvatarMood(System.currentTimeMillis())
    /** Reads the visible text of the app behind the panel at each ask, when the user turned that on (#123). */
    private val screenContext = ScreenContextSession(ctx, scope)
    /** The running screen-cloud switch refresh or rule write (#123); cancelled when the panel closes. */
    private var screenCloudJob: Job? = null
    /** A rule write in flight; refreshes and asks wait for it so they read the stored rule. */
    private var screenCloudWrite: Job? = null

    private var bubbleView: BubbleFrame? = null
    private var bubbleOwner: OverlayLifecycleOwner? = null
    private var panelView: PanelFrame? = null
    private var panelOwner: OverlayLifecycleOwner? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var clockJob: Job? = null
    private var guardJob: Job? = null
    private var askJob: Job? = null
    private var atlasJob: Job? = null
    private var speechJob: Job? = null
    private var roamJob: Job? = null
    private var roamResumeJob: Job? = null
    private var roamHomeJob: Job? = null
    private var roamSettingsJob: Job? = null
    private var soundSettingsJob: Job? = null
    /** The "Roam on screen" switch, mirrored from settings while the bubble is shown. */
    private var roamEnabled = false
    /** The "Companion sounds" switch, mirrored from settings while the bubble is shown. */
    private var soundsEnabled = CompanionSounds.DEFAULT_ENABLED
    /** No roam target or move before this time: the 30 s cooldown after a touch. */
    private var roamHoldUntilMs = 0L
    private var roamTrail = RoamTrail.EMPTY
    private val roamRandom = Random(System.nanoTime())
    /** Full text of the current answer for read-aloud; the panel shows only a preview. */
    private var answerText: String? = null
    /** The shown answer answers a screen or image turn (or built on one): no remote voice reads it aloud. */
    private var answerOnDeviceOnly = true
    private var hidden = false
    /**
     * Explicit feedback (#116): one judgement per answer, enums and numbers only, to the debug log.
     * No prompt or answer text ever reaches it.
     */
    private val feedback = FeedbackLedger { e -> ctx.graph.debugLog.add("feedback", detail = FeedbackLedger.describe(e)) }
    /** Increments at each answer (or error row) shown in the panel. */
    private var answerSeq = 0L
    /**
     * The last question asked from the panel and its macro, kept in memory only so Retry can re-send it.
     * Invariant: cleared when the panel closes ([closePanel]), when the overlay hides or the service stops
     * ([hide]), and on every Private-mode change ([privacyJob]). Never written to disk or the log.
     */
    private var lastAsk: Pair<String, Macro?>? = null
        set(v) { field = v; panel = panel.copy(canRetry = v != null) }
    private var privacyJob: Job? = null
    private var lastOutsideCloseMs = 0L

    private var pose by mutableStateOf(mood.pose)
    private var poseStart by mutableLongStateOf(mood.poseStartMs)
    private var frame by mutableIntStateOf(0)
    private var nextFrame by mutableIntStateOf(0)
    private var frameBlend by mutableFloatStateOf(0f)
    private var outgoingPose by mutableStateOf<AvatarPose?>(null)
    private var outgoingFrame by mutableIntStateOf(0)
    private var crossfadeAlpha by mutableFloatStateOf(0f)
    private var atlas by mutableStateOf<AvatarSprite?>(null)
    // Not "avatarMode": its generated setter would clash with setAvatarMode(AvatarMode) on the JVM.
    private var currentAvatarMode by mutableStateOf(AvatarMode.DEFAULT)
    private var currentConfig by mutableStateOf(Configuration(ctx.resources.configuration))
    private var themeMode by mutableStateOf(ThemeMode.SYSTEM)
    private var panel by mutableStateOf(PanelState())
    // Not "name": its generated setter would clash with setName(String) on the JVM.
    private var companionName by mutableStateOf(CompanionName.DEFAULT)
    private var sizeDp by mutableIntStateOf(EdgeDock.BUBBLE_DP)

    val isShowing: Boolean get() = bubbleView != null

    private val density get() = ctx.resources.displayMetrics.density
    private val bubblePx get() = (sizeDp * density).roundToInt()
    private val marginPx get() = (EdgeDock.MARGIN_DP * density).roundToInt()

    /** Screen on/off and Battery Saver restart the frame clock (it stops while the screen is off). */
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { restartClock(); restartRoam() }
    }

    fun setTheme(mode: ThemeMode) { themeMode = mode }
    fun setAvatarMode(mode: AvatarMode) { currentAvatarMode = mode }

    /** The companion's name (#108) for the panel, the TalkBack label and the clipboard label. */
    fun setName(raw: String) {
        companionName = CompanionName.normalize(raw)
        updateLabel()
    }

    /**
     * Bubble diameter in dp (clamped and snapped by [EdgeDock.bubbleDp]). While showing, the window is
     * resized in place: same edge, same relative height, kept on screen. An open panel closes, since it
     * was placed against the old bubble.
     */
    fun setSize(dp: Int) {
        val d = EdgeDock.bubbleDp(dp)
        if (d == sizeDp) return
        val v = bubbleView
        val p = bubbleParams
        if (v == null || p == null) { sizeDp = d; return }
        val (w, h, _, top, _, bottom) = screen()
        val edge = EdgeDock.snap(p.x + bubblePx / 2, w)
        val f = EdgeDock.toFraction(p.y, h, bubblePx)
        sizeDp = d
        p.width = bubblePx; p.height = bubblePx
        p.x = EdgeDock.dockedX(edge, w, bubblePx, marginPx)
        p.y = EdgeDock.clampY(EdgeDock.fromFraction(f, h, bubblePx), h, bubblePx, top, bottom)
        runCatching { wm.updateViewLayout(v, p) }
        closePanel()
    }

    /** Re-reads the imported atlas (after an import or a reset in the app). */
    fun reloadAtlas() {
        // A sheet can be up to 8.4 MP (about 33 MB decoded): decode off the main thread, publish on [scope].
        atlasJob?.cancel()
        atlasJob = scope.launch { atlas = withContext(Dispatchers.IO) { atlasStore.load() } }
    }

    fun signal(s: AvatarSignal) {
        val prev = pose
        mood.on(s, System.currentTimeMillis())
        sync(suppressPoseSound = s is AvatarSignal.Touched, previousPose = prev)
    }

    private fun sync(suppressPoseSound: Boolean = false, previousPose: AvatarPose = pose) {
        val changed = mood.pose != pose || mood.poseStartMs != poseStart
        val newPose = mood.pose
        if (newPose != pose) {
            outgoingPose = pose
            outgoingFrame = frame
        }
        pose = newPose; poseStart = mood.poseStartMs
        updateLabel()
        if (changed) {
            restartClock()
            if (!suppressPoseSound) playSound(CompanionSounds.onPoseChange(previousPose, newPose))
        }
    }

    private fun playSound(sound: CompanionSound?) {
        if (sound == null) return
        soundPlayer.playIfAllowed(
            sound = sound,
            enabled = soundsEnabled,
            overlayShowing = isShowing,
            overlayHidden = hidden,
            speechPlaying = ctx.graph.speech.state.value.busy,
        )
    }

    /** TalkBack label follows the pose, whichever path changed it (signal or timeout). */
    private fun updateLabel() {
        val v = bubbleView ?: return
        val label = "$companionName, ${pose.label}. Tap to ask, long-press to open the app."
        if (v.contentDescription != label) v.contentDescription = label
    }

    /** Adds the bubble. Returns false without the overlay grant or if the system refuses the window. */
    fun show(edge: DockEdge, yFraction: Float): Boolean {
        if (bubbleView != null) return true
        if (!Settings.canDrawOverlays(ctx)) return false
        reloadAtlas()
        val (w, h, _, top, _, bottom) = screen()
        val y = EdgeDock.clampY(EdgeDock.fromFraction(yFraction, h, bubblePx), h, bubblePx, top, bottom)
        val params = overlayParams(focusable = false).apply {
            width = bubblePx; height = bubblePx
            x = EdgeDock.dockedX(edge, w, bubblePx, marginPx)
            this.y = y
        }
        val owner = OverlayLifecycleOwner()
        val compose = ComposeView(ctx).apply {
            owner.attachTo(this)
            // The frame around it is the one accessible node (a button); the drawing is decoration.
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setContent {
                CompositionLocalProvider(LocalConfiguration provides currentConfig) {
                    LatticeEdgeTheme(themeMode) {
                        AvatarBubble(
                            name = companionName,
                            pose = pose,
                            frame = frame,
                            atlas = atlas,
                            size = sizeDp.dp,
                            avatarMode = currentAvatarMode,
                            mood = moodForPose(pose),
                            nextFrame = nextFrame,
                            frameBlend = frameBlend,
                            outgoingPose = outgoingPose,
                            outgoingFrame = outgoingFrame,
                            crossfadeAlpha = crossfadeAlpha,
                        )
                    }
                }
            }
        }
        val frameView = BubbleFrame(ctx).apply {
            owner.attachTo(this)
            addView(compose)
        }
        if (runCatching { wm.addView(frameView, params) }.isFailure) { owner.destroy(); return false }
        owner.resume()
        bubbleView = frameView; bubbleOwner = owner; bubbleParams = params
        updateLabel()
        ContextCompat.registerReceiver(
            ctx, powerReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF)
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        guardJob = scope.launch {
            combine(ScreenGuard.inCall, ScreenGuard.passwordField, ScreenGuard.fullScreen, AppPresence.inApp) { call, pwd, full, inApp ->
                OverlayGuard.hideReason(call, pwd, full, inApp)
            }.collect { reason -> setHidden(reason != null) }
        }
        screenContext.start()
        // A Private-mode change, either way, drops the question kept for Retry.
        privacyJob = scope.launch {
            ctx.graph.settings.flow.map { it.privateMode }.distinctUntilChanged().drop(1).collect { lastAsk = null }
        }
        // The "Roam on screen" switch and its trail, mirrored live. A switch change starts or
        // stops the clock; a trail-only change is picked up by the next target.
        roamSettingsJob = scope.launch {
            ctx.graph.settings.flow.map { it.avatarRoam to it.avatarRoamTrail }.distinctUntilChanged().collect { (on, raw) ->
                val changed = on != roamEnabled
                roamEnabled = on
                roamTrail = RoamTrail.decode(raw)
                when {
                    changed && !on -> returnToDock()
                    changed && on -> restartRoam()
                }
            }
        }
        soundSettingsJob = scope.launch {
            ctx.graph.settings.flow.map { it.companionSounds }.distinctUntilChanged().collect { on ->
                soundsEnabled = on
                if (!on) soundPlayer.stop()
            }
        }
        // The panel's Speak/Stop pill follows the shared speech state (#112).
        speechJob = scope.launch {
            ctx.graph.speech.state.collect { s ->
                val on = s.isActive(SpeechController.OVERLAY_ID)
                if (panel.speaking != on) panel = panel.copy(speaking = on)
            }
        }
        signal(AvatarSignal.Appeared)
        restartClock()
        return true
    }

    fun hide() {
        closePanel()
        lastAsk = null
        privacyJob?.cancel(); privacyJob = null
        roamJob?.cancel(); roamJob = null
        roamResumeJob?.cancel(); roamResumeJob = null
        roamHomeJob?.cancel(); roamHomeJob = null
        roamSettingsJob?.cancel(); roamSettingsJob = null
        soundSettingsJob?.cancel(); soundSettingsJob = null
        roamEnabled = false
        soundsEnabled = CompanionSounds.DEFAULT_ENABLED
        soundPlayer.stop()
        roamHoldUntilMs = 0L
        clockJob?.cancel(); clockJob = null
        guardJob?.cancel(); guardJob = null
        screenContext.stop()
        speechJob?.cancel(); speechJob = null
        if (bubbleView != null) runCatching { ctx.unregisterReceiver(powerReceiver) }
        bubbleView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
        bubbleOwner?.destroy()
        bubbleView = null; bubbleOwner = null; bubbleParams = null
        // The next show() adds a visible bubble, so the guard's first value must apply again.
        hidden = false
    }

    /** Guard: hide both windows at once (no animation), show again when the reason clears. */
    private fun setHidden(h: Boolean) {
        if (h == hidden) return
        hidden = h
        if (h) { soundPlayer.stop(); closePanel() }
        bubbleView?.visibility = if (h) android.view.View.GONE else android.view.View.VISIBLE
        restartClock()
        restartRoam()
    }

    /** Rotation, display, or night-mode change: refresh Compose configuration and keep the docked edge. */
    fun onConfigurationChanged(newConfig: Configuration? = null) {
        currentConfig = Configuration(newConfig ?: ctx.resources.configuration)
        val v = bubbleView ?: return
        val p = bubbleParams ?: return
        val (oldW, _, _, _, _, _) = lastScreen ?: screen()
        val edge = EdgeDock.snap(p.x + bubblePx / 2, oldW)
        val oldH = lastScreen?.h ?: screen().h
        val f = EdgeDock.toFraction(p.y, oldH, bubblePx)
        val (w, h, _, top, _, bottom) = screen()
        p.x = EdgeDock.dockedX(edge, w, bubblePx, marginPx)
        p.y = EdgeDock.clampY(EdgeDock.fromFraction(f, h, bubblePx), h, bubblePx, top, bottom)
        runCatching { wm.updateViewLayout(v, p) }
        closePanel()
        roamHomeJob?.cancel(); roamHomeJob = null
        restartRoam()
        if (!roamEnabled) returnToDock()
    }

    /** One sprite clock for bubble and panel; stops with the screen, slows for Battery Saver. */
    private fun restartClock() {
        clockJob?.cancel()
        if (bubbleView == null || hidden) return
        clockJob = scope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                val ticked = mood.tick(now)
                if (ticked != pose) {
                    val prev = pose
                    outgoingPose = prev
                    outgoingFrame = frame
                    pose = ticked; poseStart = mood.poseStartMs; updateLabel()
                    playSound(CompanionSounds.onPoseChange(prev, ticked))
                }
                val reduced = reducedMotion()
                val saver = pm?.isPowerSaveMode == true
                val animate = FrameClock.animates(saver, reduced)
                val elapsed = (now - poseStart).coerceAtLeast(0L)
                val motion = atlas?.layout?.motion(pose) ?: AvatarMotion.orb(pose)
                val sample = motion.sample(elapsed, reduced = !animate)
                frame = sample.frame
                nextFrame = sample.nextFrame
                frameBlend = sample.blend
                val fade = if (outgoingPose != null) AvatarMotion.crossfade(elapsed, motion.crossfadeMs, reduced = !animate) else 0f
                crossfadeAlpha = fade
                if (fade <= 0f) outgoingPose = null
                val wait = FrameClock.intervalMs(
                    motion = motion,
                    elapsedMs = elapsed,
                    screenOn = pm?.isInteractive != false,
                    powerSave = saver,
                    reducedMotion = reduced,
                    crossfading = fade > 0f,
                ) ?: break
                delay(wait)
            }
        }
    }

    /** Animator or transition scale 0 ("Remove animations") counts as reduced motion. */
    private fun reducedMotion(): Boolean {
        val cr = ctx.contentResolver
        return Settings.Global.getFloat(cr, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f ||
            Settings.Global.getFloat(cr, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) == 0f
    }

    private fun onTap() {
        // Barge-in (D2): touching her stops any reply being read aloud.
        ctx.graph.speech.stopAll()
        signal(AvatarSignal.Touched)
        // A tap on the bubble first reaches the panel as an outside touch; don't reopen what it just closed.
        if (System.currentTimeMillis() - lastOutsideCloseMs < 400) {
            playSound(CompanionSound.BUBBLE_TAP)
            return
        }
        if (panelView != null) {
            playSound(CompanionSound.BUBBLE_TAP)
            closePanel(userInitiated = true)
        } else {
            openPanel()
        }
    }

    /** Snaps to the nearest edge, keeps the bubble on screen, and saves where it rests. */
    private fun settle() {
        val v = bubbleView ?: return
        val p = bubbleParams ?: return
        val (w, h, _, top, _, bottom) = screen()
        val edge = EdgeDock.snap(p.x + bubblePx / 2, w)
        p.x = EdgeDock.dockedX(edge, w, bubblePx, marginPx)
        p.y = EdgeDock.clampY(p.y, h, bubblePx, top, bottom)
        runCatching { wm.updateViewLayout(v, p) }
        val f = EdgeDock.toFraction(p.y, h, bubblePx)
        // App scope: the save survives the service stopping right after a drag.
        ctx.graph.appScope.launch { ctx.graph.settings.setAvatarDock(edge.name, f) }
    }

    /**
     * Touch: stop the move at once and hold roam for [Roam.TOUCH_HOLD_MS]. A tap must land on a
     * still target; a drag must not fight the clock. A timer resumes the roam after the cooldown.
     */
    private fun holdRoam() {
        roamJob?.cancel(); roamJob = null
        roamHomeJob?.cancel(); roamHomeJob = null
        roamHoldUntilMs = System.currentTimeMillis() + Roam.TOUCH_HOLD_MS
        roamResumeJob?.cancel()
        roamResumeJob = scope.launch {
            delay(Roam.TOUCH_HOLD_MS + Roam.TICK_MS)
            restartRoam()
        }
    }

    /**
     * Starts, stops or restarts the roam clock. The loop waits out the touch cooldown, then glides
     * to a target inside the live safe area and rests. Every guard is checked before each move and
     * on every tick, so a guard change stops the window in a frame or two, and the coroutine ends
     * instead of polling.
     */
    private fun restartRoam() {
        roamJob?.cancel(); roamJob = null
        if (!roamEnabled) return
        roamHomeJob?.cancel(); roamHomeJob = null
        if (!roamGateAllows()) return
        roamJob = scope.launch {
            while (isActive) {
                if (!roamGateAllows()) return@launch
                val hold = roamHoldUntilMs - System.currentTimeMillis()
                if (hold > 0) { delay(hold); continue }
                val v = bubbleView ?: return@launch
                val p = bubbleParams ?: return@launch
                val s = screen()
                val b = Roam.bounds(s.w, s.h, s.left, s.top, s.right, s.bottom, bubblePx, marginPx)
                val fromX = b.clampX(p.x)
                val fromY = b.clampY(p.y)
                if (fromX != p.x || fromY != p.y) {
                    p.x = fromX; p.y = fromY
                    runCatching { wm.updateViewLayout(v, p) }
                }
                val (toX, toY) = Roam.nextTarget(
                    b, fromX, fromY, density, roamRandom,
                    avoid = roamTrail.toPixels(b).takeLast(2),
                )
                roamTrail = roamTrail.plus(Roam.trailPoint(b, toX, toY))
                saveRoamTrail()
                val ms = Roam.durationMs(Roam.distancePx(fromX, fromY, toX, toY), density, roamRandom)
                val started = System.currentTimeMillis()
                var t = 0f
                while (isActive && t < 1f) {
                    if (!roamGateAllows()) return@launch
                    t = ((System.currentTimeMillis() - started).toFloat() / ms).coerceIn(0f, 1f)
                    val (x, y) = Roam.point(fromX, fromY, toX, toY, t)
                    p.x = x; p.y = y
                    // Touchable the whole time: no FLAG_NOT_TOUCHABLE is ever added.
                    runCatching { wm.updateViewLayout(v, p) }
                    delay(Roam.TICK_MS)
                }
                if (!roamGateAllows()) return@launch
                delay(Roam.restMs(roamRandom))
            }
        }
    }

    /** Saves the newest targets over time; the app scope survives the service stopping. */
    private fun saveRoamTrail() {
        val raw = roamTrail.encode()
        ctx.graph.appScope.launch { ctx.graph.settings.setAvatarRoamTrail(raw) }
    }

    /**
     * A Roam-off move to the saved dock. It never writes the dock, never adds to the trail, and
     * stops on a touch, a hidden bubble, an open panel, screen off, Battery Saver or reduced motion.
     */
    private fun returnToDock() {
        roamJob?.cancel(); roamJob = null
        roamHomeJob?.cancel(); roamHomeJob = null
        if (roamEnabled || bubbleView == null || bubbleParams == null) return
        roamHomeJob = scope.launch {
            val prefs = runCatching { ctx.graph.settings.snapshot() }.getOrNull() ?: return@launch
            val edge = DockEdge.fromStored(prefs.avatarEdge)
            val yFraction = prefs.avatarY
            fun allowed(): Boolean = !roamEnabled && Roam.canReturn(
                showing = bubbleView != null,
                hidden = hidden,
                panelOpen = panelView != null,
                screenOn = pm?.isInteractive != false,
                powerSave = pm?.isPowerSaveMode == true,
                reducedMotion = reducedMotion(),
                nowMs = System.currentTimeMillis(),
                holdUntilMs = roamHoldUntilMs,
            )
            if (!allowed()) return@launch
            val v = bubbleView ?: return@launch
            val p = bubbleParams ?: return@launch
            val s = screen()
            val b = Roam.bounds(s.w, s.h, s.left, s.top, s.right, s.bottom, bubblePx, marginPx)
            val (homeX, homeY) = Roam.home(b, edge, yFraction)
            val fromX = b.clampX(p.x)
            val fromY = b.clampY(p.y)
            if (fromX == homeX && fromY == homeY) {
                p.x = homeX; p.y = homeY
                runCatching { wm.updateViewLayout(v, p) }
                return@launch
            }
            val ms = Roam.durationMs(Roam.distancePx(fromX, fromY, homeX, homeY), density, roamRandom)
            val started = System.currentTimeMillis()
            var t = 0f
            while (isActive && t < 1f) {
                if (!allowed()) return@launch
                t = ((System.currentTimeMillis() - started).toFloat() / ms).coerceIn(0f, 1f)
                val (x, y) = Roam.point(fromX, fromY, homeX, homeY, t)
                p.x = x; p.y = y
                runCatching { wm.updateViewLayout(v, p) }
                delay(Roam.TICK_MS)
            }
            if (allowed()) {
                p.x = homeX; p.y = homeY
                runCatching { wm.updateViewLayout(v, p) }
            }
        }
    }

    private fun roamGateAllows(): Boolean = Roam.canMove(
        enabled = roamEnabled,
        showing = bubbleView != null,
        hidden = hidden,
        panelOpen = panelView != null,
        screenOn = pm?.isInteractive != false,
        powerSave = pm?.isPowerSaveMode == true,
        reducedMotion = reducedMotion(),
        nowMs = System.currentTimeMillis(),
        holdUntilMs = 0L,
    )

    private fun openPanel() {
        val anchor = bubbleParams ?: return
        val (w, h, _, _, _, _) = screen()
        val side = (12 * density).roundToInt()
        val above = anchor.y >= h / 2
        val params = overlayParams(focusable = true).apply {
            width = (w - 2 * side).coerceAtLeast(bubblePx)
            height = WindowManager.LayoutParams.WRAP_CONTENT
            // Top half: the panel's top edge sits just below the bubble.
            // Bottom half: gravity BOTTOM measures y up from the screen bottom, so h - anchor.y is the
            // distance from the bottom to the bubble's top edge; the panel's bottom sits just above it.
            gravity = (if (above) Gravity.BOTTOM else Gravity.TOP) or Gravity.CENTER_HORIZONTAL
            x = 0
            y = if (above) h - anchor.y + marginPx else anchor.y + bubblePx + marginPx
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        val maxDp = (EdgeDock.panelMaxHeight(h) / density).dp
        val owner = OverlayLifecycleOwner()
        val compose = ComposeView(ctx).apply {
            owner.attachTo(this)
            setContent {
                CompositionLocalProvider(LocalConfiguration provides currentConfig) {
                LatticeEdgeTheme(themeMode) {
                    Box {
                        AvatarPanel(
                            companionName, pose, frame, atlas, panel, maxHeight = maxDp,
                            avatarMode = currentAvatarMode, mood = moodForPose(pose),
                            nextFrame = nextFrame,
                            frameBlend = frameBlend,
                            outgoingPose = outgoingPose,
                            outgoingFrame = outgoingFrame,
                            crossfadeAlpha = crossfadeAlpha,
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
                            onRetry = ::retry,
                            onPin = ::togglePin,
                            onSpeak = ::toggleSpeech,
                            onOpenApp = ::openApp,
                            onHide = { ctx.graph.appScope.launch { ctx.graph.settings.setAvatarOverlay(false) } },
                            onClose = { closePanel(userInitiated = true) },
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
        }
        val frameView = PanelFrame(ctx, onDismiss = { outside ->
            if (outside) lastOutsideCloseMs = System.currentTimeMillis()
            closePanel(userInitiated = true)
        }).apply { owner.attachTo(this); addView(compose) }
        if (runCatching { wm.addView(frameView, params) }.isFailure) { owner.destroy(); return }
        owner.resume()
        panelView = frameView; panelOwner = owner
        panel = panel.copy(screenCloud = null, screenCloudConfirm = false)
        playSound(CompanionSound.PANEL_OPEN)
        refreshScreenCloud()
        restartRoam()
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

    /**
     * Closes the panel. Only a [userInitiated] close (Close, outside touch, back, bubble tap) of a shown answer
     * can be a Dismissed; system closes (rotation, screen guard, resize, Open app) emit nothing. Either way the
     * answer is closed in the ledger, so it can no longer be Retried, and the kept question is dropped.
     */
    private fun closePanel(userInitiated: Boolean = false) {
        if (panel.answer != null && !panel.busy &&
            feedback.closed(answerSeq, System.currentTimeMillis(), userInitiated) != null
        ) {
            signal(AvatarSignal.Dismissed)
        }
        panelView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
        panelOwner?.destroy()
        panelView = null; panelOwner = null
        // Closing the panel stops its answer being read aloud (D2); speech started in the app keeps going.
        ctx.graph.speech.stop(SpeechController.OVERLAY_ID)
        // A finished answer is stale once the panel closes; a running ask keeps going and shows on reopen.
        if (!panel.busy) { panel = panel.copy(answer = null, status = null, answerMacro = null); answerText = null; lastAsk = null }
        screenCloudJob?.cancel(); screenCloudJob = null
        panel = panel.copy(screenCloud = null, screenCloudConfirm = false)
        restartRoam()
    }

    /**
     * Sends through the same chat path as the app and the notification reply (shared history).
     * With a quick-macro chip selected (#115) or tone/JSON options enabled (#200 / CHI-91), the
     * prompt must pass the pre-dispatch gate (G1) first; a hard stop shows its code in the status
     * line and nothing is sent. Every free-text ask also passes through ZeroPlaceholderGate.
     */
    private fun ask() {
        val text = panel.input.trim()
        if (text.isEmpty() || panel.busy) return
        val macro = panel.selectedMacro
        val hasToneOrJson = panel.tone != Tone.NEUTRAL || panel.structuredJson
        val gateId = macro?.name ?: "TONE_ADJUSTMENT"
        val instruction: String? = if (macro == null && !hasToneOrJson) {
            when (val gate = OverlayMacros.validateFreeText(text, "OVERLAY_FREE_TEXT")) {
                is GateResult.HardStop -> {
                    panel = panel.copy(status = OverlayMacros.blockedStatus(gate.failure), answer = null)
                    return
                }
                is GateResult.Pass -> null
            }
        } else if (macro != null) {
            when (val gate = OverlayMacros.expand(macro, text)) {
                is GateResult.HardStop -> {
                    panel = panel.copy(status = OverlayMacros.blockedStatus(gate.failure), answer = null)
                    return
                }
                is GateResult.Pass -> {
                    val base = gate.value.instruction
                    if (hasToneOrJson) {
                        val combined = PromptBuilder.system(PromptBuilder.Spec(tone = panel.tone, structuredJson = panel.structuredJson)) + "\n" + base
                        when (val combinedGate = ZeroPlaceholderGate.validatePreDispatch(combined + "\n\n" + text, gateId)) {
                            is GateResult.HardStop -> {
                                panel = panel.copy(status = OverlayMacros.blockedStatus(combinedGate.failure), answer = null)
                                return
                            }
                            is GateResult.Pass -> combined
                        }
                    } else {
                        base
                    }
                }
            }
        } else {
            val sysPrompt = PromptBuilder.system(PromptBuilder.Spec(tone = panel.tone, structuredJson = panel.structuredJson))
            when (val gate = ZeroPlaceholderGate.validatePreDispatch(sysPrompt + "\n\n" + text, gateId)) {
                is GateResult.HardStop -> {
                    panel = panel.copy(status = OverlayMacros.blockedStatus(gate.failure), answer = null)
                    return
                }
                is GateResult.Pass -> sysPrompt
            }
        }
        // Barge-in (D2): a new ask silences the last answer.
        ctx.graph.speech.stopAll()
        answerText = null
        lastAsk = text to macro
        val queued = ctx.graph.chat.streaming.value != null
        panel = panel.copy(busy = true, answer = null, answerIsError = false, status = if (queued) "Waiting for the reply already running…" else null)
        signal(AvatarSignal.Busy)
        // The route tag names this ask's engine, not the one of a reply it was queued behind.
        val watch = AskEngineWatch(queued)
        askJob = scope.launch {
            // A child of this ask: cancelled with it, even if it is cancelled before it starts.
            val engineWatch = launch(start = CoroutineStart.UNDISPATCHED) {
                ctx.graph.chat.streaming.collect { r -> watch.observe(r != null, r?.engine) }
            }
            try {
                // A switch tapped just before Ask is stored first, so this ask reads the rule as shown.
                screenCloudWrite?.join()
                val screen = screenContext.prepare()
                if (screen.status != null) panel = panel.copy(status = screen.status)
                // The app behind may have changed since the panel opened: keep the switch naming the right one.
                if (screen.blocks != null) refreshScreenCloud()
                // With auto-speak on, the answer is read sentence by sentence as it streams (#126).
                val reply = ctx.graph.speech.sendSpoken(ctx.graph.chat.streaming, SpeechController.OVERLAY_ID, { SpeechController.OVERLAY_ID }, always = true) {
                    ctx.graph.chat.send(text, systemExtra = instruction, screen = screen.blocks)
                }
                // Keep the question and macro on failure so it can be retried without retyping;
                // on success clear both, so the next ask is not silently gated with the old macro.
                panel = panel.copy(
                    busy = false, status = null, answer = reply.preview(MAX_ANSWER), answerIsError = reply.isError,
                    input = if (reply.isError) panel.input else "",
                    // A pinned chip (#116) stays selected for the next ask.
                    selectedMacro = if (reply.isError) panel.selectedMacro else panel.pinnedMacro,
                    answerMacro = macro,
                )
                feedback.begin(++answerSeq, System.currentTimeMillis(), reply.isError, RouteTag.of(watch.engine), macro)
                // Only a real reply can be read aloud; an error row keeps no speakable text.
                answerText = if (reply.isError) null else reply.content
                answerOnDeviceOnly = reply.onDeviceOnly
                // The pose (talk or error) comes from ChatRepository.finished via the service.
            } catch (e: CancellationException) {
                panel = panel.copy(busy = false, status = "Cancelled.", answer = null)
                throw e
            } catch (e: Exception) {
                panel = panel.copy(busy = false, status = null, answer = "Could not answer: ${e.message ?: e.javaClass.simpleName}", answerIsError = true)
                feedback.begin(++answerSeq, System.currentTimeMillis(), failed = true, route = null, macro = macro)
                signal(AvatarSignal.Replied(failed = true))
            } finally {
                engineWatch.cancel()
            }
        }
    }

    /** Speak/Stop pill: reads the whole answer (not just the preview), or stops it. */
    private fun toggleSpeech() {
        if (panel.answerIsError) return
        val a = answerText ?: return
        ctx.graph.speech.toggle(SpeechController.OVERLAY_ID, a, answerOnDeviceOnly)
    }

    private fun copyAnswer() {
        val a = panel.answer ?: return
        ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(companionName, a))
        feedback.kept(answerSeq, System.currentTimeMillis())
        signal(AvatarSignal.Kept)
    }

    /**
     * Retry pill (#116): re-sends the last question with the same macro through the same chat path.
     * Route: Retry does not pin the engine. It goes through [ask] again, so every gate runs again (macro
     * expand, zero-placeholder, tone/JSON) and routing reads the current Private mode and screen rules, so it
     * can never go where a fresh ask could not. It also re-reads the current screen, which may now be a
     * different app. On an error row it re-asks without a Retried event or pose change.
     */
    private fun retry() {
        val (text, macro) = lastAsk ?: return
        if (panel.busy || panel.answer == null) return
        if (feedback.retried(answerSeq, System.currentTimeMillis()) != null) signal(AvatarSignal.Retried)
        panel = panel.copy(input = text, selectedMacro = macro)
        ask()
    }

    /** Pin pill (#116): pins the answer's quick-macro chip so it stays selected; tapping again unpins. */
    private fun togglePin() {
        val m = panel.answerMacro ?: return
        if (panel.answerIsError) return
        if (panel.pinnedMacro == m) {
            panel = panel.copy(pinnedMacro = null)
            return
        }
        panel = panel.copy(pinnedMacro = m, selectedMacro = if (panel.busy) panel.selectedMacro else m)
        if (feedback.pinned(answerSeq, System.currentTimeMillis()) != null) signal(AvatarSignal.PinSkill)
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

    private data class Screen(val w: Int, val h: Int, val left: Int, val top: Int, val right: Int, val bottom: Int)
    private var lastScreen: Screen? = null

    private fun screen(): Screen {
        val m = wm.currentWindowMetrics
        val ins = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        return Screen(m.bounds.width(), m.bounds.height(), ins.left, ins.top, ins.right, ins.bottom).also { lastScreen = it }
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
                    holdRoam()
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

    private fun moodForPose(p: AvatarPose): InstrumentMood = when (p) {
        AvatarPose.ERROR -> InstrumentMood.FAULT
        AvatarPose.GENERATING -> InstrumentMood.FOCUSED
        AvatarPose.TALK -> InstrumentMood.REMOTE_LINK
        AvatarPose.APPROVED -> InstrumentMood.LOCAL_FLOW
        AvatarPose.TUNING -> InstrumentMood.CAUTION
        AvatarPose.WAVE -> InstrumentMood.VFX_CHARGE
        AvatarPose.IDLE, AvatarPose.STANDBY -> InstrumentMood.CALM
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
