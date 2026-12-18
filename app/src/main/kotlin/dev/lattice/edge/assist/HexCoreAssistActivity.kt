package dev.lattice.edge.assist

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import dev.lattice.edge.voice.HubListener
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.graph
import dev.lattice.edge.overlay.ScreenAsk
import dev.lattice.edge.ui.components.ToggleRow
import dev.lattice.edge.screen.FillPlan
import dev.lattice.edge.overlay.ScreenGuard
import dev.lattice.edge.overlay.FormFillPort
import dev.lattice.edge.overlay.FormCapture
import dev.lattice.edge.screen.ScreenPicture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import dev.lattice.edge.ui.MainActivity
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.LatticeEdgeTheme
import kotlinx.coroutines.launch

/**
 * The panel the assist gesture opens (#152): what HexCore saw on the screen (status only, never the text),
 * a question box, the answer, and Open in Chat. The screen goes with the question only; the turn lands in the
 * main chat like any other, and a screen turn stays on-device unless the app's own cloud rule allowed it.
 */
class HexCoreAssistActivity : ComponentActivity() {
    private var ask by mutableStateOf(ScreenAsk(null, null))

    /** The screenshot's description for the current [ask], started as soon as the panel has it. */
    private var picture: Deferred<String?>? = null
    private var pictureStatus by mutableStateOf<String?>(null)

    /** The form-filling step the panel is on (HexCore acts); reset for every new screen. */
    private var form by mutableStateOf<FormUi>(FormUi.Idle)

    // The question, its answer and whether one is running: here, not in the composable, so a spoken question
    // (heard by [ear]) is sent the same way as a typed one.
    private var question by mutableStateOf("")
    private var answer by mutableStateOf<String?>(null)
    private var busy by mutableStateOf(false)

    /**
     * Chi 2026-12-18: "once you hit that button, it's listening". The panel opens listening with the phone's
     * on-device recognizer (the Hub's ear: audio never leaves the phone, never stored). What is heard becomes
     * the question and is sent; the answer is read aloud. The mic then stays off (so it never hears its own
     * answer) until Listen is tapped. Stops when the panel leaves the screen.
     */
    private var hearing by mutableStateOf(HubListener.Hearing.OFF)
    private var micNote by mutableStateOf<String?>(null)
    private var autoListened = false
    private val ear by lazy {
        HubListener(
            this,
            onHeard = { heard -> question = heard; send() },
            onState = { hearing = it },
            onFailure = { code -> graph.debugLog.add("assist", detail = "mic error $code") },
            onGaveUp = { micNote = "The microphone stopped. Tap Listen to try again, or type." },
        )
    }
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) listen() else micNote = "Microphone not allowed. Type your question, or allow it in App info > Permissions."
    }

    private fun micGranted() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Starts listening for one question; asks for the microphone first when it is not allowed yet. */
    private fun listen() {
        if (busy) return
        if (!HubListener.available(this)) { micNote = "This phone has no on-device speech recognizer. Type your question."; return }
        if (!micGranted()) { askMic.launch(Manifest.permission.RECORD_AUDIO); return }
        micNote = null
        graph.speech.stopAll()
        ear.start()
    }

    override fun onResume() {
        super.onResume()
        // Once per panel opening: listening starts by itself; after that only the Listen button starts it.
        if (!autoListened) { autoListened = true; listen() }
    }

    override fun onPause() {
        ear.stop()
        super.onPause()
    }

    /** Sends [question] with the screen (typed or heard). The turn finishes in app scope even if the panel closes. */
    private fun send() {
        val q = question.trim()
        if (q.isEmpty() || busy) return
        ear.stop()
        busy = true
        val textBlocks = ask.blocks
        val pending = picture
        graph.appScope.launch {
            // A described picture joins the screen text; the turn then stays on the phone.
            val described = pending?.let { withTimeoutOrNull(ScreenPicture.DESCRIBE_TIMEOUT_MS) { runCatching { it.await() }.getOrNull() } }
            val blocks = described?.let { ScreenPicture.withPicture(textBlocks, null, it) } ?: textBlocks
            val reply = runCatching {
                graph.speech.sendSpoken(graph.chat.streaming, always = true) { graph.chat.send(q, screen = blocks) }
            }.getOrNull()
            // content, not text: an error row keeps its message there.
            answer = reply?.content?.takeIf { it.isNotBlank() } ?: "Could not answer."
            busy = false
        }
    }

    private fun use(next: ScreenAsk) {
        ask = next
        form = FormUi.Idle
        picture?.cancel()
        picture = if (next.pictureAllowed) graph.appScope.async { describe() } else null.also { AssistHandoff.takePicture()?.recycle() }
    }

    /**
     * Waits briefly for the gesture's screenshot, then has Gemini Nano describe it on the phone. Null when
     * there is no screenshot ("Use screenshot" off), Nano is not available, or it fails. The bitmap is
     * dropped after the call; only the description's length is logged.
     */
    private suspend fun describe(): String? {
        pictureStatus = "Reading the picture of the screen…"
        var bitmap = AssistHandoff.takePicture()
        var waited = 0L
        while (bitmap == null && waited < PICTURE_WAIT_MS) {
            delay(100); waited += 100
            bitmap = AssistHandoff.takePicture()
        }
        if (bitmap == null) {
            pictureStatus = "Text only: turn on \"Use screenshot\" in the assistant settings to add pictures."
            return null
        }
        val text = try {
            withTimeoutOrNull(ScreenPicture.DESCRIBE_TIMEOUT_MS) {
                graph.nano.describeImage(bitmap, ScreenPicture.PROMPT, ScreenPicture.MAX_TOKENS)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } finally {
            bitmap.recycle()
        }
        val clean = ScreenPicture.clean(text)
        pictureStatus = if (clean != null) "Text and picture of the screen. On-device only." else "Text only: Gemini Nano could not read the picture."
        graph.debugLog.add("assist", detail = "picture ${if (clean != null) "chars=${clean.length}" else "none"}")
        return clean
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AssistHandoff.take()?.let { use(it) }
        setContent {
            val s by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
            LatticeEdgeTheme(s.themeMode) { Panel() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A second gesture while the panel is open brings that screen instead, and listens again.
        AssistHandoff.take()?.let { use(it); autoListened = false }
    }

    @androidx.compose.runtime.Composable
    private fun Panel() {
        Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(InstrumentSpacing.lg), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("HexCore", style = MaterialTheme.typography.titleMedium)
                Text(ask.status ?: "No screen attached.", style = MaterialTheme.typography.bodySmall)
                pictureStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                    Text(
                        micNote ?: when {
                            busy -> "Thinking"
                            hearing == HubListener.Hearing.HEARING -> "Hearing you"
                            hearing == HubListener.Hearing.LISTENING -> "Listening. Ask about this screen."
                            else -> "Tap Listen to speak, or type."
                        },
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    PillButton(
                        if (hearing == HubListener.Hearing.OFF) "Listen" else "Stop",
                        onClick = { if (hearing == HubListener.Hearing.OFF) listen() else ear.stop() },
                        filled = hearing == HubListener.Hearing.OFF,
                        enabled = !busy,
                    )
                }
                OutlinedTextField(
                    value = question, onValueChange = { question = it; ear.stop() }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth(), placeholder = { Text("Ask about this screen") },
                )
                answer?.let {
                    Text(it, Modifier.heightIn(max = InstrumentSpacing.xxxl * 7).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodyMedium)
                }
                FormSection()
                PilotSection()
                Row(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                    PillButton(if (busy) "Thinking" else "Ask", onClick = { send() }, filled = true, enabled = !busy && question.isNotBlank())
                    PillButton("Open in Chat", onClick = {
                        startActivity(Intent(this@HexCoreAssistActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        finish()
                    })
                    PillButton("Close", onClick = { ear.stop(); graph.speech.stopAll(); finish() })
                }
            }
        }
    }

    /**
     * "Fill this form": offered only for a screen the privacy rules allowed (a Ready screen, so not never-AI,
     * deny-listed, a sensitive field or Private mode), with the screen guard service on and form filling allowed
     * by the user. The plan lists every field: what goes where, and what is left alone and why. Nothing is typed
     * until the user taps Fill; the panel then closes so the form is in view while Hex fills it.
     */
    @androidx.compose.runtime.Composable
    private fun FormSection() {
        if (!ask.pictureAllowed || ask.host == null) return
        val s by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
        val port = ScreenGuard.formFill
        val small = MaterialTheme.typography.bodySmall
        when {
            port == null -> {
                Text("To let HexCore fill forms, turn on Lattice Edge under Settings > Accessibility.", style = small)
                PillButton("Open Accessibility settings", onClick = {
                    startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                })
            }
            !s.formFillAllowed -> ToggleRow(
                "Let HexCore fill forms",
                "HexCore shows what it would type and where. It types only after you tap Fill, and never into password, card or code fields.",
                checked = false,
                onChange = { v -> graph.appScope.launch { graph.settings.setFormFillAllowed(v) } },
            )
            else -> when (val f = form) {
                FormUi.Idle -> PillButton("Fill this form", onClick = { prepareForm(port) })
                FormUi.Working -> Text("Reading the form and your memory on this phone…", style = small)
                is FormUi.Message -> {
                    Text(f.text, style = small)
                    f.plan?.let { PlanList(it, null) }
                }
                is FormUi.Planned -> {
                    Text("HexCore would fill ${f.plan.steps.size} field(s) in ${f.capture.appLabel ?: "this app"} (answers by ${f.engine}, on this phone). Untick any you want left alone.", style = small)
                    PlanList(f.plan, f.chosen)
                    Row(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                        val n = f.chosen.count { it }
                        PillButton("Fill $n", onClick = { startFill(port, f) }, filled = true, enabled = n > 0)
                        PillButton("Cancel", onClick = { form = FormUi.Idle })
                    }
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun PlanList(plan: FillPlan, chosen: androidx.compose.runtime.snapshots.SnapshotStateList<Boolean>?) {
        Column(Modifier.heightIn(max = InstrumentSpacing.xxxl * 6).verticalScroll(rememberScrollState())) {
            plan.steps.forEachIndexed { i, step ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    if (chosen != null) androidx.compose.material3.Checkbox(checked = chosen[i], onCheckedChange = { chosen[i] = it })
                    Text("${step.field.label.ifEmpty { "Field ${step.field.index}" }}: ${step.value}", style = MaterialTheme.typography.bodyMedium)
                }
            }
            plan.skipped.forEach { (field, why) ->
                Text("${field.label.ifEmpty { "Field ${field.index}" }}: left alone, ${why.words}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    /**
     * Hex Pilot spike (test): "Tap it" taps the one thing on the screen with the typed name, in Settings, Clock or
     * Messages only, after Hex flies there. Off until the user turns it on here; needs the screen guard service.
     * Never taps anything that sends, buys, deletes or posts, and never a password or private field.
     */
    @androidx.compose.runtime.Composable
    private fun PilotSection() {
        if (!dev.lattice.edge.pilot.PilotGate.enabled(this) || !ask.pictureAllowed || ask.host == null || ask.host !in dev.lattice.edge.screen.PilotRules.SPIKE_APPS) return
        val s by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
        val port = ScreenGuard.pilot ?: return
        var target by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
        if (!s.pilotAllowed) {
            ToggleRow(
                "Let HexCore tap for me (test)",
                "Type a name and HexCore flies to that button and taps it, in Settings, Clock or Messages only. Never anything that sends, buys, deletes or posts. Stop is always on screen.",
                checked = false,
                onChange = { v -> graph.appScope.launch { graph.settings.setPilotAllowed(v) } },
            )
            return
        }
        OutlinedTextField(
            value = target, onValueChange = { target = it }, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Name of the button to tap") }, singleLine = true,
        )
        PillButton("Tap it", onClick = { startTap(port, target) }, filled = true, enabled = target.isNotBlank())
    }

    private fun startTap(port: dev.lattice.edge.pilot.PilotPort, query: String) {
        val host = ask.host
        graph.appScope.launch {
            val theme = graph.settings.snapshot().themeMode
            // The panel closes first so the app is in view; then Hex flies and taps.
            kotlinx.coroutines.delay(CLOSE_BEFORE_FILL_MS)
            runCatching { port.tapNode(query.trim(), host, theme) }
        }
        finish()
    }

    private fun prepareForm(port: FormFillPort) {
        form = FormUi.Working
        val expectedHost = ask.host
        graph.appScope.launch {
            val capture = runCatching { port.formCapture() }.getOrNull()
            form = when {
                capture == null -> FormUi.Message("No form fields found on this screen.")
                capture.host != expectedHost -> FormUi.Message("The app behind the panel changed. Close and try again.")
                else -> when (val r = runCatching { FormFillPlanner(graph).plan(capture) }.getOrElse { FormPlanResult.Failed("Could not plan: ${it.javaClass.simpleName}") }) {
                    is FormPlanResult.Ready -> FormUi.Planned(capture, r.plan, r.engine, androidx.compose.runtime.mutableStateListOf(*Array(r.plan.steps.size) { true }))
                    is FormPlanResult.Failed -> FormUi.Message(r.message, r.plan)
                }
            }
        }
    }

    private fun startFill(port: FormFillPort, f: FormUi.Planned) {
        val steps = f.plan.steps.filterIndexed { i, _ -> f.chosen[i] }
        graph.appScope.launch {
            val theme = graph.settings.snapshot().themeMode
            // The panel closes first so the form is in view; then Hex fills it.
            kotlinx.coroutines.delay(CLOSE_BEFORE_FILL_MS)
            val out = runCatching { port.fill(f.capture, steps, theme) }.getOrNull()
            graph.debugLog.add("formfill", detail = out?.let { "filled=${it.filled} skipped=${it.skipped} stopped=${it.stopped} ${it.reason ?: ""}".trim() } ?: "fill failed")
        }
        finish()
    }

    private companion object {
        /** How long the panel takes to close before Hex starts filling. */
        const val CLOSE_BEFORE_FILL_MS = 300L

        /** How long the panel waits for the gesture's screenshot after it opens. */
        const val PICTURE_WAIT_MS = 1_500L
    }
}

/** The panel's form-filling step. */
private sealed interface FormUi {
    data object Idle : FormUi
    data object Working : FormUi
    data class Message(val text: String, val plan: FillPlan? = null) : FormUi
    class Planned(
        val capture: FormCapture,
        val plan: FillPlan,
        val engine: String,
        val chosen: androidx.compose.runtime.snapshots.SnapshotStateList<Boolean>,
    ) : FormUi
}
