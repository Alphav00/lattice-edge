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
class HexCoreVoiceService : VoiceInteractionService()

class HexCoreSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = HexCoreAssistSession(this)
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

/** One assist gesture's screen, handed from the session to the activity in memory only (never stored). */
object AssistHandoff {
    private val slot = AtomicReference<ScreenAsk?>(null)
    fun put(ask: ScreenAsk) = slot.set(ask)
    fun take(): ScreenAsk? = slot.getAndSet(null)

    /**
     * The gesture's screenshot, downscaled to [ScreenPicture.MAX_SIDE_PX], in memory only. It can arrive
     * before or after the screen text; the panel takes it, and uses it only when its ask allows a picture.
     */
    private val picture = AtomicReference<Bitmap?>(null)
    fun putPicture(b: Bitmap?) = picture.set(b)
    fun takePicture(): Bitmap? = picture.getAndSet(null)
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
    private val noAssist = Runnable { fallback("no assist data in ${ASSIST_WAIT_MS} ms", "Screen text is off. Turn on \"Use text from screen\" in the assistant settings.") }
    private var shownFlags = 0
    private var gotAssist = false

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        showing++
        handled = false
        gotAssist = false
        shownFlags = showFlags
        AssistHandoff.putPicture(null)
        main.removeCallbacks(noAssist)
        // Never over the lock screen (the metadata already says so; this is the backstop).
        if (context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) { handled = true; hide(); return }
        if (showFlags and VoiceInteractionSession.SHOW_WITH_ASSIST != 0) main.postDelayed(noAssist, ASSIST_WAIT_MS)
        else open(ScreenAsk(null, null))
    }

    override fun onHandleAssist(state: VoiceInteractionSession.AssistState) {
        gotAssist = true
        if (handled || !state.isFocused) return
        main.removeCallbacks(noAssist)
        handled = true
        val structure = state.assistStructure ?: run { fallback("assist structure null", "No screen text came with this. \"Use text from screen\" may be off in the assistant settings."); return }
        val snap = snapshot(structure)
        val graph = context.graph
        val shown = showing
        graph.appScope.launch {
            val ask = runCatching {
                // The in-app opt-in ("Use the screen in answers", off by default) counts here too: picking
                // HexCore as the assistant is not by itself consent to read other apps.
                if (!graph.settings.snapshot().screenContextEnabled) ScreenAsk(null, "Screen reading is off. Turn on \"Use the screen in answers\" in Lattice Edge settings.")
                else screenAsk(context, snap)
            }.getOrElse { ScreenAsk(null, "Screen context unavailable here.") }
            graph.debugLog.add("assist", detail = "${ask.blocks?.logWords() ?: "no screen"}; showFlags=$shownFlags windows=${snap.nodes.size} nodes")
            main.post { if (shown == showing) open(ask) }
        }
    }

    /**
     * The system sends a screenshot with the gesture when the user allows it ("Use screenshot" in the
     * assistant settings). Kept in memory only, downscaled; never over the lock screen (onShow hides first).
     */
    override fun onHandleScreenshot(screenshot: Bitmap?) {
        AssistHandoff.putPicture(screenshot?.let { scaledForModel(it) })
    }

    override fun onHide() {
        showing++
        main.removeCallbacks(noAssist)
        super.onHide()
    }

    /**
     * The system gave no screen text (its "Use text from screen" switch is off, or it never called back).
     * When the user turned on the screen guard (Accessibility) and "Use the screen in answers", read the app
     * in front through that instead, with the same privacy rules. Every case is logged (words only, no screen
     * text) so Status > Debug shows which step failed.
     */
    private fun fallback(why: String, message: String) {
        handled = true
        val graph = context.graph
        val shown = showing
        graph.appScope.launch {
            val on = graph.settings.snapshot().screenContextEnabled
            val port = ScreenGuard.snapshots
            val ask = runCatching {
                when {
                    !on -> ScreenAsk(null, "Screen reading is off. Turn on \"Use the screen in answers\" in Lattice Edge settings.")
                    port == null -> ScreenAsk(null, "$message Or turn on Lattice screen guard under Accessibility and HexCore can read the screen that way.")
                    else -> port.snapshot()?.let { screenAsk(context, it) } ?: ScreenAsk(null, message)
                }
            }.getOrElse { ScreenAsk(null, "Screen context unavailable here.") }
            graph.debugLog.add("assist", detail = "fallback: $why; showFlags=$shownFlags assistCallback=$gotAssist screenSwitch=$on guardOn=${port != null} -> ${if (ask.blocks != null) "read via guard" else "no screen"}")
            main.post { if (shown == showing) open(ask) }
        }
    }

    private fun open(ask: ScreenAsk) {
        handled = true
        AssistHandoff.put(ask)
        runCatching { startAssistantActivity(Intent(context, HexCoreAssistActivity::class.java)) }
        hide()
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
        val SECRET_HINTS = listOf("password", "creditcard", "otp", "securitycode")
    }
}
