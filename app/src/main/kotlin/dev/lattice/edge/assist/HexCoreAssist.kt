package dev.lattice.edge.assist

import android.app.assist.AssistStructure
import android.content.Intent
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
import dev.lattice.edge.overlay.screenAsk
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
}

class HexCoreAssistSession(service: VoiceInteractionSessionService) : VoiceInteractionSession(service) {
    private val main = Handler(Looper.getMainLooper())
    private var handled = false
    // The user may have turned off "Use text from screen": open anyway after a short wait.
    private val noAssist = Runnable { open(ScreenAsk(null, "Screen text is off. Turn on \"Use text from screen\" in the assistant settings.")) }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        handled = false
        main.removeCallbacks(noAssist)
        if (showFlags and VoiceInteractionSession.SHOW_WITH_ASSIST != 0) main.postDelayed(noAssist, ASSIST_WAIT_MS)
        else open(ScreenAsk(null, null))
    }

    override fun onHandleAssist(state: VoiceInteractionSession.AssistState) {
        if (handled || !state.isFocused) return
        val structure = state.assistStructure ?: return
        main.removeCallbacks(noAssist)
        handled = true
        val snap = snapshot(structure)
        val graph = context.graph
        graph.appScope.launch {
            val ask = runCatching { screenAsk(context, snap) }.getOrElse { ScreenAsk(null, "Screen context unavailable here.") }
            graph.debugLog.add("assist", detail = ask.blocks?.logWords() ?: "no screen")
            main.post { open(ask) }
        }
    }

    override fun onHide() {
        main.removeCallbacks(noAssist)
        super.onHide()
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
        override val sensitive: Boolean get() = n.autofillHints?.any { h -> SECRET_HINTS.any { h.contains(it, ignoreCase = true) } } == true
        override val children: List<AssistView> get() = (0 until n.childCount).map { ViewNodeAdapter(n.getChildAt(it)) }
    }

    private companion object {
        const val ASSIST_WAIT_MS = 1_500L
        val SECRET_HINTS = listOf("password", "creditcard", "otp", "securitycode")
    }
}
