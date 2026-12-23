package dev.lattice.edge.assist

import android.app.KeyguardManager
import android.app.assist.AssistStructure
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.view.View
import dev.lattice.edge.graph
import dev.lattice.edge.overlay.ScreenAsk
import dev.lattice.edge.overlay.ScreenGuard
import dev.lattice.edge.overlay.screenAsk
import dev.lattice.edge.screen.ScreenPicture
import dev.lattice.edge.screen.ScreenSnapshot
import dev.lattice.edge.screen.ScreenSource
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.launch

/**
 * HexCore as Android's digital assistant (#152). Picked by the user in Settings > Apps > Default apps >
 * Digital assistant app (the role cannot be requested by a dialog). The assist gesture (long-press power,
 * corner swipe) opens [HexCoreAssistSession], which reads the app in front once, applies the same privacy
 * rules as the overlay's screen ask (redaction, never-AI and deny lists, per-app cloud rule, Private mode),
 * and opens [HexCoreAssistActivity] with the result. No Accessibility service is involved.
 */
class HexCoreVoiceService : VoiceInteractionService() {
    // Android runs this service only while Lattice Edge holds the assistant role; the setup check shows it.
    override fun onReady() {
        super.onReady()
        AssistTrace.serviceRunning = true
        runCatching { graph.debugLog.add("assist", detail = "assistant service ready") }
    }

    override fun onShutdown() {
        AssistTrace.serviceRunning = false
        runCatching { graph.debugLog.add("assist", detail = "assistant service shut down") }
        super.onShutdown()
    }
}

class HexCoreSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        AssistTrace.begin(this, "session made")
        return HexCoreAssistSession(this)
    }
}

/**
 * Required for the assistant to be listed (`recognitionService` in the metadata). HexCore listens with the
 * phone's own on-device recognizer, so this one refuses every request.
 */
class HexCoreRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: RecognitionService.Callback?) {
        runCatching { listener?.error(SpeechRecognizer.ERROR_CLIENT) }
    }
    override fun onCancel(listener: RecognitionService.Callback?) {}
    override fun onStopListening(listener: RecognitionService.Callback?) {}
}

/** Panel words shared by the session and the panel. */
object AssistWords {
    /** The in-app screen switch is off: the panel offers a one-tap switch next to this line. */
    const val SWITCH_OFF = "Screen reading is off in Lattice Edge."

    /**
     * The phone switch that feeds the panel. It lives in Android, not in this app: Settings > Apps >
     * Default apps > Digital assistant app. The panel shows an Open button whenever its status holds this.
     */
    const val SETTINGS_HINT = "Android's assistant settings"

    /** The other way to let Lattice read the screen: the Lattice screen guard under Accessibility. */
    const val GUARD_HINT = "Or turn on the Lattice screen guard under Accessibility and Lattice can read the screen that way."

    /**
     * How to turn the screen context on. Android folded the old "Use text from screen" and "Use screenshot"
     * switches into one "Use screen and app data" toggle on the Digital assistant app screen, and that screen
     * has no gear icon, so the old wording sent people looking for a switch that is no longer there.
     */
    const val HOW_TO = "Open $SETTINGS_HINT (Settings > Apps > Default apps > Digital assistant app) and turn on \"Use screen and app data\". $GUARD_HINT"

    /** Opens the Digital assistant app screen; the default-apps list when a phone has no such screen. */
    fun settingsIntents(): List<android.content.Intent> = listOf(
        android.content.Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS),
        android.content.Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
        android.content.Intent(android.provider.Settings.ACTION_SETTINGS),
    )
}

/** One assist gesture's screen, handed from the session to the activity in memory only (never stored). */
object AssistHandoff {
    private val slot = AtomicReference<ScreenAsk?>(null)
    fun put(ask: ScreenAsk) = slot.set(ask)
    fun take(): ScreenAsk? = slot.getAndSet(null)

    /** Set by the session: the panel calls it once it is on screen, so the session can hide. */
    @Volatile var onPanelShown: (() -> Unit)? = null

    /**
     * The gesture's screenshot, downscaled to [ScreenPicture.MAX_SIDE_PX], in memory only. It can arrive
     * before or after the screen text; the panel takes it, and uses it only when its ask allows a picture.
     */
    private val picture = AtomicReference<Bitmap?>(null)
    fun putPicture(b: Bitmap?) = picture.set(b)
    fun takePicture(): Bitmap? = picture.getAndSet(null)
}

/**
 * The platform's show bits, copied by name at compile time. Keeping them as constants here means the
 * helper below stays pure (a unit test must not need the Android framework) and the numbers can never
 * drift from the platform's own.
 */
private const val SHOW_WITH_ASSIST = VoiceInteractionSession.SHOW_WITH_ASSIST
private const val SHOW_WITH_SCREENSHOT = VoiceInteractionSession.SHOW_WITH_SCREENSHOT
private const val SHOW_SOURCE_ASSIST_GESTURE = VoiceInteractionSession.SHOW_SOURCE_ASSIST_GESTURE
private const val SHOW_WITH_ASSIST_STRUCTURE_SCREEN_CONTENT = VoiceInteractionSession.SHOW_WITH_ASSIST_STRUCTURE_SCREEN_CONTENT

/**
 * Names the show flags Android passes to [VoiceInteractionSession.onShow], bit by bit: "assist"
 * (SHOW_WITH_ASSIST), "screenshot" (SHOW_WITH_SCREENSHOT), "gesture" (SHOW_SOURCE_ASSIST_GESTURE,
 * the power-button gesture) and "screen content" (SHOW_WITH_ASSIST_STRUCTURE_SCREEN_CONTENT). A bit
 * the platform adds later is reported raw as "flags=N".
 *
 * The old label called everything but SHOW_WITH_ASSIST "no screen asked", which was wrong for the
 * ordinary power-button gesture: the phone asks for the screen and delivers it anyway (Chi 2026-12-21).
 */
internal fun showFlagsLabel(flags: Int): String {
    val names = mutableListOf<String>()
    if (flags and SHOW_WITH_ASSIST != 0) names += "assist"
    if (flags and SHOW_WITH_SCREENSHOT != 0) names += "screenshot"
    if (flags and SHOW_SOURCE_ASSIST_GESTURE != 0) names += "gesture"
    if (flags and SHOW_WITH_ASSIST_STRUCTURE_SCREEN_CONTENT != 0) names += "screen content"
    val rest = flags and (
        SHOW_WITH_ASSIST or SHOW_WITH_SCREENSHOT or SHOW_SOURCE_ASSIST_GESTURE or
            SHOW_WITH_ASSIST_STRUCTURE_SCREEN_CONTENT
        ).inv()
    if (rest != 0) names += "flags=$rest"
    return if (names.isEmpty()) "flags=$flags" else names.joinToString("+")
}

/** [b] as a software ARGB_8888 bitmap whose long side is at most [maxSide]; null when it cannot be copied. */
internal fun scaledForModel(b: Bitmap, maxSide: Int = ScreenPicture.MAX_SIDE_PX): Bitmap? = runCatching {
    val soft = if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b
    val long = maxOf(soft.width, soft.height)
    if (long <= maxSide) soft
    else Bitmap.createScaledBitmap(soft, soft.width * maxSide / long, soft.height * maxSide / long, true).also { scaled ->
        // Our own software copy is only a step on the way: free it once the scaled one exists. The caller's
        // bitmap is never freed here (the caller owns it).
        if (soft !== b && scaled !== soft) soft.recycle()
    }
}.getOrNull()

class HexCoreAssistSession(service: VoiceInteractionSessionService) : VoiceInteractionSession(service) {
    private val main = Handler(Looper.getMainLooper())
    private var handled = false
    // Bumped on every show and hide: an assist result that arrives for an older showing is dropped.
    private var showing = 0
    // The user may have turned off "Use text from screen": open anyway after a short wait.
    // When the phone did call back but never for the app in front (F4, Chi 2026-12-19), say that instead.
    private val noAssist = Runnable {
        if (gotAssist) fallback("assist data only for windows not in focus", "The phone sent no text for the app in front. Try again with that app open and in focus.")
        else fallback("no assist data in ${ASSIST_WAIT_MS} ms", "Android sent no screen text. ${AssistWords.HOW_TO}")
    }
    private var shownFlags = 0
    private var lastOpenAt = -REOPEN_GUARD_MS
    private var gotAssist = false

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        // Chi 2026-12-20: the trace looped shown > fallback > panel > shown. A show that arrives right after we
        // opened the panel is that echo, not a new gesture: hide and do not open a second panel.
        if (android.os.SystemClock.elapsedRealtime() - lastOpenAt < REOPEN_GUARD_MS) { AssistTrace.step(context, "repeat show ignored"); hide(); return }
        showing++
        handled = false
        gotAssist = false
        shownFlags = showFlags
        AssistTrace.step(context, "shown (${showFlagsLabel(showFlags)})")
        AssistHandoff.putPicture(null)
        main.removeCallbacks(noAssist)
        // Never over the lock screen (the metadata already says so; this is the backstop).
        if (context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) { AssistTrace.step(context, "locked: not opened"); handled = true; hide(); return }
        // Pixel capture 2026-12-19: the power-button gesture reports no screen flag yet the phone still sends the
        // screen a moment later ("screen data (app in front)"). Opening at once dropped it and the panel said "No screen
        // attached". Always wait for it; the timeout falls back to the accessibility read, then to opening without a screen.
        main.postDelayed(noAssist, ASSIST_WAIT_MS)
    }

    override fun onHandleAssist(state: VoiceInteractionSession.AssistState) {
        gotAssist = true
        AssistTrace.step(context, "screen data (${if (state.isFocused) "app in front" else "other window"})")
        if (handled || !state.isFocused) return
        main.removeCallbacks(noAssist)
        handled = true
        val structure = state.assistStructure ?: run { fallback("assist structure null", "Android sent no screen text. ${AssistWords.HOW_TO}"); return }
        val assistSnap = snapshot(structure)
        val graph = context.graph
        val shown = showing
        graph.appScope.launch {
            val ask = runCatching {
                // The in-app opt-in ("Use the screen in answers", off by default) counts here too: picking
                // HexCore as the assistant is not by itself consent to read other apps.
                if (!graph.settings.snapshot().screenContextEnabled) ScreenAsk(null, AssistWords.SWITCH_OFF)
                else screenAsk(context, kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { withFullPage(assistSnap) })
            }.getOrElse { ScreenAsk(null, "Screen context unavailable here.") }
            graph.debugLog.add("assist", detail = "${ask.blocks?.logWords() ?: "no screen"}; showFlags=$shownFlags windows=${assistSnap.nodes.size} nodes")
            main.post { if (shown == showing) open(ask) }
        }
    }

    /**
     * The system sends a screenshot with the gesture when the user allows it ("Use screenshot" in the
     * assistant settings). Kept in memory only, downscaled; never over the lock screen (onShow hides first).
     */
    override fun onHandleScreenshot(screenshot: Bitmap?) {
        if (screenshot == null) {
            AssistHandoff.putPicture(null)
            context.graph.debugLog.add("assist", detail = "screenshot callback: null bitmap")
            return
        }
        val scaled = scaledForModel(screenshot)
        AssistHandoff.putPicture(scaled)
        if (scaled == null) {
            context.graph.debugLog.add("assist", detail = "screenshot callback: scaled_null (${screenshot.width}x${screenshot.height} ${screenshot.config})")
        } else {
            context.graph.debugLog.add("assist", detail = "screenshot callback: ready (${scaled.width}x${scaled.height})")
        }
    }

    /**
     * Android calls this just before [onHandleAssist] hands over a null structure when the transfer failed (a very
     * large page, data cleared by a newer request, corrupt data). Chi 2026-12-20: "assist structure null" with the
     * switch on. Only the exception's class name is traced, never its message (it can name page content).
     */
    override fun onAssistStructureFailure(failure: Throwable) {
        AssistTrace.step(context, "structure transfer failed: ${failure.javaClass.simpleName}")
        context.graph.debugLog.add("assist", detail = "assist structure failure: ${failure.javaClass.name}")
    }

    override fun onHide() {
        showing++
        main.removeCallbacks(noAssist)
        super.onHide()
    }

    /**
     * Both powers (Chi 2026-12-19): the assist structure is what the phone shows now; when the screen guard
     * (Accessibility) is on, its whole node tree adds the page text that is scrolled off screen. Same app only, text
     * already in the assist snapshot is not repeated, and the same masking and caps apply downstream.
     * Whether Chrome exposes a long page's off-screen text is UNVERIFIED.
     */
    private fun withFullPage(assist: ScreenSnapshot): ScreenSnapshot {
        val full = runCatching { ScreenGuard.snapshots?.snapshotScrolled() }.getOrNull() ?: return assist
        if (full.hostPackage == null || full.hostPackage != assist.hostPackage) return assist
        val seen = assist.nodes.mapTo(HashSet()) { it.text }
        val extra = full.nodes.filter { it.text.isNotBlank() && it.text !in seen }
        return if (extra.isEmpty()) assist else assist.copy(nodes = assist.nodes + extra)
    }

    /**
     * The system gave no screen text (its "Use text from screen" switch is off, or it never called back).
     * When the user turned on the screen guard (Accessibility) and "Use the screen in answers", read the app
     * in front through that instead, with the same privacy rules. Every case is logged (words only, no screen
     * text) so Status > Debug shows which step failed.
     */
    private fun fallback(why: String, message: String) {
        handled = true
        AssistTrace.step(context, "fallback: $why")
        val graph = context.graph
        val shown = showing
        graph.appScope.launch {
            val on = graph.settings.snapshot().screenContextEnabled
            val port = ScreenGuard.snapshots
            val ask = runCatching {
                when {
                    !on -> ScreenAsk(null, AssistWords.SWITCH_OFF)
                    port == null -> ScreenAsk(null, if (message.contains(AssistWords.GUARD_HINT)) message else "$message ${AssistWords.GUARD_HINT}")
                    else -> port.snapshot()?.let { screenAsk(context, it) } ?: ScreenAsk(null, message)
                }
            }.getOrElse { ScreenAsk(null, "Screen context unavailable here.") }
            // userDisabled holds the flags the user turned off (SHOW_WITH_ASSIST, SHOW_WITH_SCREENSHOT), so this
            // line tells an OS-level null structure apart from a switch that is off. No screen text is logged.
            val userDisabled = userDisabledShowContext
            graph.debugLog.add("assist", detail = "fallback: $why; showFlags=$shownFlags userDisabled=$userDisabled assistCallback=$gotAssist screenSwitch=$on guardOn=${port != null} -> ${if (ask.blocks != null) "read via guard" else "no screen"}")
            main.post { if (shown == showing) open(ask) }
        }
    }

    /**
     * Opens the panel. Every outcome is traced (Chi 2026-12-19: the gesture did nothing, and the old code
     * swallowed a failed start). If the assistant start fails, the panel is started as a plain activity
     * (the assistant's bound service may start activities from the background). The session hides once the
     * panel says it is on screen, or after [HIDE_BACKSTOP_MS], instead of at once: hiding in the same moment
     * as the start is one unproved cause, and waiting costs nothing.
     */
    private fun open(ask: ScreenAsk) {
        handled = true
        lastOpenAt = android.os.SystemClock.elapsedRealtime()
        AssistHandoff.put(ask)
        val intent = Intent(context, HexCoreAssistActivity::class.java)
        val started = runCatching { startAssistantActivity(intent) }
        if (started.isSuccess) {
            AssistTrace.step(context, "panel asked to open")
        } else {
            AssistTrace.step(context, "assistant start failed: ${started.exceptionOrNull()?.javaClass?.simpleName}")
            val again = runCatching { context.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            AssistTrace.step(context, if (again.isSuccess) "panel asked to open (plain start)" else "plain start failed: ${again.exceptionOrNull()?.javaClass?.simpleName}")
        }
        val shown = showing
        AssistHandoff.onPanelShown = { main.post { if (shown == showing) hide() } }
        main.postDelayed({ if (shown == showing) hide() }, HIDE_BACKSTOP_MS)
    }

    private fun snapshot(s: AssistStructure): ScreenSnapshot {
        val roots = (0 until s.windowNodeCount).map { ViewNodeAdapter(s.getWindowNodeAt(it).rootViewNode) }
        val pkg = s.activityComponent?.packageName
        val label = pkg?.let { p -> runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(p, 0)).toString() }.getOrNull() }
        return ScreenSnapshot(
            source = ScreenSource.ASSIST,
            hostPackage = pkg,
            appLabel = label,
            windowTitle = (0 until s.windowNodeCount).firstNotNullOfOrNull { s.getWindowNodeAt(it).title?.toString()?.takeIf { t -> t.isNotBlank() } },
            nodes = AssistNodes.flatten(roots),
            focusedField = AssistNodes.focusedField(roots),
            capturedAtMillis = System.currentTimeMillis(),
        )
    }

    private class ViewNodeAdapter(private val n: AssistStructure.ViewNode) : AssistView {
        override val text: String? get() = n.text?.toString()
        override val contentDescription: String? get() = n.contentDescription?.toString()
        override val className: String? get() = n.className
        override val idEntry: String? get() = n.idEntry
        override val inputType: Int get() = n.inputType
        override val visible: Boolean get() = n.visibility == View.VISIBLE
        override val focused: Boolean get() = n.isFocused
        // Autofill hints the app set for secrets (password, card, one-time code); the redactor drops these.
        // Also a web page's <input type=password>, which carries no Android input type.
        override val sensitive: Boolean get() =
            n.autofillHints?.any { h -> SECRET_HINTS.any { h.contains(it, ignoreCase = true) } } == true ||
                n.htmlInfo?.attributes?.any { it.first.equals("type", true) && it.second.equals("password", true) } == true
        override val children: List<AssistView> get() = (0 until n.childCount).map { ViewNodeAdapter(n.getChildAt(it)) }
    }

    private companion object {
        const val ASSIST_WAIT_MS = 2_500L
        const val HIDE_BACKSTOP_MS = 3_000L
        const val REOPEN_GUARD_MS = 5_000L
        val SECRET_HINTS = listOf("password", "creditcard", "otp", "securitycode")
    }
}
