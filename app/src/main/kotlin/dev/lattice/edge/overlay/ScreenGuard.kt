package dev.lattice.edge.overlay

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.graphics.Rect
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.ContextCompat
import dev.lattice.edge.screen.FocusedField
import dev.lattice.edge.screen.ScreenNode
import dev.lattice.edge.screen.ScreenHost
import dev.lattice.edge.screen.ScreenSnapshot
import dev.lattice.edge.screen.ScreenSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Signals that hide Val for a moment. Each one is opt-in:
 * - calls: [CallWatcher], with READ_PHONE_STATE when granted, else the audio mode (no permission);
 * - password fields: [ValGuardService], an Accessibility service the user turns on by hand (it can also
 *   read the visible text once per ask, when the user turned that on: see [ValGuardService.snapshot]);
 * - full-screen video: also [ValGuardService], from the window list (no system bar on screen and
 *   the active app window covering the display).
 */
object ScreenGuard {
    private val _inCall = MutableStateFlow(false)
    private val _passwordField = MutableStateFlow(false)
    private val _fullScreen = MutableStateFlow(false)
    val inCall: StateFlow<Boolean> = _inCall.asStateFlow()
    val passwordField: StateFlow<Boolean> = _passwordField.asStateFlow()
    val fullScreen: StateFlow<Boolean> = _fullScreen.asStateFlow()

    @Volatile private var snapshotPort: ScreenSnapshotPort? = null

    /** The running guard service as a snapshot source, or null when the service is off. */
    val snapshots: ScreenSnapshotPort? get() = snapshotPort

    /** The running guard service as HexCore's form filler, or null when the service is off. */
    val formFill: FormFillPort? get() = snapshotPort as? FormFillPort

    /** The running guard service as the Hex Pilot spike's tapper, or null when the service is off. */
    val pilot: dev.lattice.edge.pilot.PilotPort? get() = snapshotPort as? dev.lattice.edge.pilot.PilotPort

    internal fun setSnapshotPort(p: ScreenSnapshotPort?) { snapshotPort = p }

    internal fun setInCall(v: Boolean) { _inCall.value = v }
    internal fun setPasswordField(v: Boolean) { _passwordField.value = v }
    internal fun setFullScreen(v: Boolean) { _fullScreen.value = v }

    fun phoneStateGranted(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    /** True when the user has turned on Val's screen guard under Settings > Accessibility. */
    fun accessibilityOn(ctx: Context): Boolean {
        val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(ctx, ValGuardService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }
}

/** Reads the visible text of the app in front, once, on demand (#123). Null when it cannot be read. */
interface ScreenSnapshotPort {
    fun snapshot(): ScreenSnapshot?

    /** Like [snapshot] but also the text of views scrolled off screen (the whole page node tree). Same caps and masking. */
    fun snapshotFull(): ScreenSnapshot? = snapshot()

    /** [snapshotFull] plus scrolling the page by accessibility, reading each screen, then scrolling back. Blocks up to a few seconds: call off the main thread. */
    fun snapshotScrolled(): ScreenSnapshot? = snapshotFull()

    /** The app behind the panel, by package and label only: reads none of its text. Null when it cannot be told. */
    fun host(): ScreenHost? = null
}

/**
 * Accessibility service. Events and window changes answer two questions only: is the focused field a
 * password field, and is the app in front showing full screen (video, games)? Those paths read no text.
 *
 * Text is read in one place only, [snapshot], and only when the user turned on "Use the screen in Val's
 * answers" and asked Val something: the overlay calls it at send time, off the main thread. It reads no
 * text in the background, keeps nothing (the caller holds the result for that one ask only) and sends nothing by itself: the caller redacts it and the Router keeps
 * it on the phone unless a per-app SCREEN rule says otherwise.
 */
class ValGuardService : AccessibilityService(), ScreenSnapshotPort, FormFillPort, dev.lattice.edge.pilot.PilotPort {
    override fun onServiceConnected() {
        super.onServiceConnected()
        ScreenGuard.setSnapshotPort(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        when (e.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> ScreenGuard.setPasswordField(e.isPassword)
            // A new screen or app: re-check what holds input focus there, and full screen.
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val focused = runCatching { rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
                ScreenGuard.setPasswordField(focused?.isPassword == true)
                ScreenGuard.setFullScreen(isFullScreen())
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> ScreenGuard.setFullScreen(isFullScreen())
        }
    }

    /**
     * Full screen = the active app window covers the whole display and no system bar window is on
     * screen. Picture-in-picture windows are never active-and-full-size, so they do not count.
     */
    private fun isFullScreen(): Boolean {
        val ws = runCatching { windows }.getOrNull() ?: return false
        val display = getSystemService(WindowManager::class.java)?.maximumWindowMetrics?.bounds ?: return false
        val app = ws.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive } ?: return false
        val r = Rect().also { app.getBoundsInScreen(it) }
        val covers = r.width() >= display.width() && r.height() >= display.height()
        val barShown = ws.any { w ->
            w.type == AccessibilityWindowInfo.TYPE_SYSTEM && Rect().also { w.getBoundsInScreen(it) }.let { b ->
                !b.isEmpty && b.width() >= display.width() && b.height() < display.height() / 5
            }
        }
        return covers && !barShown
    }

    /** The topmost application window that is not ours, with its root node; null when there is none. */
    private fun topForeignWindow(): Pair<AccessibilityWindowInfo, AccessibilityNodeInfo>? {
        val ws = runCatching { windows }.getOrNull() ?: return null
        for (w in ws.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.sortedByDescending { it.layer }) {
            val r = w.root ?: continue
            if (r.packageName?.toString() != packageName) return w to r
        }
        return null
    }

    private fun appLabel(pkg: String): String? =
        runCatching { packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString() }.getOrNull()

    /** Package and label of the app behind the panel (#123 cloud switch). Reads the root node's package only, no text. */
    override fun host(): ScreenHost? {
        val pkg = topForeignWindow()?.second?.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return null
        return ScreenHost(pkg, appLabel(pkg))
    }

    /**
     * The topmost application window that is not ours (the Val panel can be the active window, so
     * `rootInActiveWindow` is not used). At most [MAX_NODES] text nodes and [MAX_MILLIS] ms. Password and
     * data-sensitive views are recorded without their text. Text and descriptions only; no screenshots.
     */
    override fun snapshot(): ScreenSnapshot? = read(fullPage = false)

    override fun snapshotFull(): ScreenSnapshot? = read(fullPage = true)

    /**
     * Scroll-and-stitch: read the page, scroll the biggest scrollable view forward by accessibility, read again, and
     * join what is new, up to [SCROLL_PAGES] screens or [SCROLL_MILLIS] ms. Then scroll back to where it was.
     * Never the main thread (it sleeps between reads).
     */
    override fun snapshotScrolled(): ScreenSnapshot? {
        val first = read(fullPage = true) ?: return null
        val started = SystemClock.uptimeMillis()
        val scroller = topForeignWindow()?.second?.let { biggestScrollable(it) } ?: return first
        val seen = HashSet<String>()
        first.nodes.forEach { seen += it.text }
        val all = ArrayList(first.nodes)
        // A page starts at the top and reads down; a chat sits at the bottom (newest) and reads up. If forward cannot
        // move, the view is at its end: go backward and put what is found ahead of what was on screen.
        var forward = true
        var steps = 0
        while (steps < SCROLL_PAGES && SystemClock.uptimeMillis() - started < SCROLL_MILLIS) {
            runCatching { scroller.refresh() }
            val moved = scroller.performAction(
                if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
            )
            if (!moved) {
                if (forward && steps == 0) { forward = false; continue }
                break
            }
            runCatching { Thread.sleep(SCROLL_SETTLE_MS) }
            val snap = read(fullPage = true) ?: break
            steps++
            val fresh = snap.nodes.filter { it.text.isNotBlank() && seen.add(it.text) }
            if (fresh.isEmpty()) break
            if (forward) all += fresh else all.addAll(0, fresh)
        }
        repeat(steps) {
            runCatching { scroller.refresh() }
            scroller.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            runCatching { Thread.sleep(SCROLL_BACK_MS) }
        }
        return first.copy(nodes = all)
    }

    private fun biggestScrollable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0L
        var visited = 0
        val r = android.graphics.Rect()
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || visited++ > MAX_VISITED * 4) return
            if (n.isScrollable) {
                n.getBoundsInScreen(r)
                val a = r.width().toLong() * r.height()
                if (a > bestArea) { bestArea = a; best = n }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return best
    }

    private fun read(fullPage: Boolean): ScreenSnapshot? {
        val started = SystemClock.uptimeMillis()
        // The whole page is bigger than what is on screen, so its caps are wider (still bounded).
        val maxNodes = if (fullPage) MAX_NODES * 4 else MAX_NODES
        val maxVisited = if (fullPage) MAX_VISITED * 4 else MAX_VISITED
        val maxMillis = if (fullPage) MAX_MILLIS * 4 else MAX_MILLIS
        val (win, root) = topForeignWindow() ?: return null
        val host = root.packageName?.toString()
        val nodes = ArrayList<ScreenNode>()
        var visited = 0
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || nodes.size >= maxNodes || visited >= maxVisited || SystemClock.uptimeMillis() - started > maxMillis) return
            visited++
            if (fullPage || n.isVisibleToUser) {
                val sensitive = Build.VERSION.SDK_INT >= 34 && n.isAccessibilityDataSensitive
                val raw = n.text ?: n.contentDescription
                val hidden = n.isPassword || sensitive
                if (hidden || !raw.isNullOrBlank()) {
                    nodes += ScreenNode(
                        text = if (hidden) "" else raw.toString(),
                        className = n.className?.toString(),
                        viewIdName = n.viewIdResourceName,
                        editable = n.isEditable,
                        password = n.isPassword,
                        sensitive = sensitive,
                        focused = n.isFocused,
                    )
                }
            }
            for (i in 0 until n.childCount) {
                val c = n.getChild(i)
                walk(c)
                @Suppress("DEPRECATION") runCatching { c?.recycle() }
            }
        }
        walk(root)
        val field = runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()?.let {
            FocusedField(inputType = it.inputType, password = it.isPassword)
        }
        val label = host?.let { appLabel(it) }
        return ScreenSnapshot(
            source = ScreenSource.ACCESSIBILITY,
            hostPackage = host,
            appLabel = label,
            windowTitle = win.title?.toString(),
            nodes = nodes,
            focusedField = field,
            capturedAtMillis = System.currentTimeMillis(),
        )
    }

    /**
     * HexCore acts: the editable fields of the app behind the panel, read once when the user taps "Fill this
     * form" (never in the background). Password and data-sensitive fields are listed without their text so the
     * plan can say they are left alone.
     */
    override fun formCapture(): FormCapture? {
        val (_, root) = topForeignWindow() ?: return null
        val host = root.packageName?.toString()
        val (fields, nodes) = readFormFields(root)
        if (fields.isEmpty()) return null
        return FormCapture(host, host?.let { appLabel(it) }, fields, nodes)
    }

    /** Types the approved values; see [runFill]. Only ever called after the user approved the plan. */
    override suspend fun fill(capture: FormCapture, steps: List<dev.lattice.edge.screen.FillStep>, themeMode: dev.lattice.edge.data.ThemeMode): FillOutcome =
        runFill(this, capture, steps, themeMode)

    /** Hex Pilot spike: see [dev.lattice.edge.pilot.runPilotPlan]. Only ever called with a plan the user approved on the card. */
    override suspend fun runPlan(plan: dev.lattice.edge.hexplan.HexPlan, approvedHash: String, themeMode: dev.lattice.edge.data.ThemeMode): dev.lattice.edge.pilot.PilotSummary =
        if (!dev.lattice.edge.pilot.PilotGate.enabled(this)) dev.lattice.edge.pilot.PilotSummary(false, 0, plan.steps.size, "the pilot test is for debug builds only", 0, null, 0, 0)
        else dev.lattice.edge.pilot.runPilotPlan(this, plan, approvedHash, themeMode, { appLabel(it) ?: it }) { topForeignWindow()?.second }

    override fun onInterrupt() = Unit

    // Also on destroy (hardening H6): the static port must never outlive this service, whichever ends first.
    override fun onDestroy() {
        if (ScreenGuard.snapshots === this) ScreenGuard.setSnapshotPort(null)
        super.onDestroy()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        ScreenGuard.setSnapshotPort(null)
        ScreenGuard.setPasswordField(false)
        ScreenGuard.setFullScreen(false)
        return super.onUnbind(intent)
    }

    private companion object {
        const val MAX_NODES = 200
        const val SCROLL_PAGES = 12
        const val SCROLL_MILLIS = 5_000L
        const val SCROLL_SETTLE_MS = 350L
        const val SCROLL_BACK_MS = 120L
        const val MAX_VISITED = 1_500
        const val MAX_MILLIS = 150L
    }
}

/** Watches for calls while the overlay is up. Call [start] / [stop] from the service. */
class CallWatcher(private val ctx: Context) {
    private var telephonyCb: TelephonyCallback? = null
    private var audioCb: AudioManager.OnModeChangedListener? = null

    fun start() {
        stop()
        val tm = ctx.getSystemService(TelephonyManager::class.java)
        if (ScreenGuard.phoneStateGranted(ctx) && tm != null) {
            val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) {
                    ScreenGuard.setInCall(state != TelephonyManager.CALL_STATE_IDLE)
                }
            }
            if (runCatching { tm.registerTelephonyCallback(ctx.mainExecutor, cb) }.isSuccess) { telephonyCb = cb; return }
        }
        // Fallback without the permission: voice and VoIP calls switch the audio mode.
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        val cb = AudioManager.OnModeChangedListener { mode -> ScreenGuard.setInCall(isCallMode(mode)) }
        am.addOnModeChangedListener(ctx.mainExecutor, cb)
        audioCb = cb
        ScreenGuard.setInCall(isCallMode(am.mode))
    }

    fun stop() {
        telephonyCb?.let { cb -> runCatching { ctx.getSystemService(TelephonyManager::class.java)?.unregisterTelephonyCallback(cb) } }
        audioCb?.let { cb -> runCatching { ctx.getSystemService(AudioManager::class.java)?.removeOnModeChangedListener(cb) } }
        telephonyCb = null; audioCb = null
        ScreenGuard.setInCall(false)
    }

    private fun isCallMode(mode: Int) =
        mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_RINGTONE
}
