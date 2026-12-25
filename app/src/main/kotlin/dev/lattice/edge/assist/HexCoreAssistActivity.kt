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
import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.graph
import dev.lattice.edge.overlay.ScreenAsk
import dev.lattice.edge.ui.components.ToggleRow
import dev.lattice.edge.screen.FillPlan
import dev.lattice.edge.overlay.ScreenGuard
import dev.lattice.edge.overlay.FormFillPort
import dev.lattice.edge.overlay.FormCapture
import dev.lattice.edge.screen.PictureLease
import dev.lattice.edge.screen.ScreenContext
import dev.lattice.edge.screen.ScreenPicture
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    private var screenWarnShown by mutableStateOf(false)
    private var autoListened = false
    private val ear by lazy {
        HubListener(
            this,
            onHeard = { heard -> question = heard; send() },
            onState = { hearing = it },
            onFailure = { code -> graph.debugLog.add("assist", detail = "mic error $code") },
            onGaveUp = { micNote = "The microphone stopped. Tap Listen to try again, or type." },
            oneShot = true,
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
        AssistTrace.step(this, AssistSetup.PANEL_OPENED)
        AssistHandoff.onPanelShown?.invoke()
        AssistHandoff.onPanelShown = null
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
        val label = appLabel(ask.host)
        val pending = picture
        graph.appScope.launch {
            // A described picture joins the screen text; the turn then stays on the phone.
            val described = pending?.let { withTimeoutOrNull(ScreenPicture.DESCRIBE_TIMEOUT_MS) { runCatching { it.await() }.getOrNull() } }
            val s = graph.settings.snapshot()
            val w = ContextBudget.effectiveWindow(s.genDefaults.contextTokens, graph.localWindowTokens)
            val blocks = described?.let {
                ScreenPicture.withPicture(textBlocks, label, it, maxCharsLocal = ScreenContext.localMaxChars(w))
            } ?: textBlocks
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
     * there is no screenshot ("Use screenshot" off), Nano is not available, or it fails. The bitmap is freed
     * only once Nano has finished with it ([PictureLease]): after a timeout or a cancel Nano may still be
     * reading it, so it is left to the garbage collector. Only the description's length is logged.
     */
    private suspend fun describe(): String? {
        showStatus("Reading the picture of the screen…")
        var bitmap = AssistHandoff.takePicture()
        var waited = 0L
        while (bitmap == null && waited < PICTURE_WAIT_MS) {
            delay(100); waited += 100
            bitmap = AssistHandoff.takePicture()
        }
        if (bitmap == null) {
            showStatus("Text only. For pictures, ${AssistWords.HOW_TO}")
            return null
        }
        val picture = bitmap
        var end: PictureLease.End? = null
        var nanoError: String? = null
        val text = PictureLease.describe(
            ScreenPicture.DESCRIBE_TIMEOUT_MS,
            release = { picture.recycle() },
            onEnd = { end = it },
        ) {
            graph.nano.describeImage(
                picture,
                ScreenPicture.PROMPT,
                ScreenPicture.MAX_TOKENS,
                onError = { nanoError = it },
            )
        }
        val clean = ScreenPicture.clean(text)
        val reason = nanoError ?: end?.name?.lowercase()
        showStatus(
            when {
                clean != null -> "Text and picture of the screen. On-device only."
                reason != null -> "Text only: Gemini Nano could not read the picture ($reason)."
                else -> "Text only: Gemini Nano could not read the picture."
            },
        )
        graph.debugLog.add(
            "assist",
            detail = "picture ${if (clean != null) "chars=${clean.length}" else "none"} (${end?.name?.lowercase()})${nanoError?.let { " reason=$it" }.orEmpty()}",
        )
        return clean
    }

    /** [pictureStatus] is Compose state read by the panel: written on the main thread only. */
    private suspend fun showStatus(text: String) = withContext(Dispatchers.Main.immediate) { pictureStatus = text }

    /** The name the phone shows for [pkg] (for the picture line's header); null when it cannot be read. */
    private fun appLabel(pkg: String?): String? = pkg?.let {
        runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(it, 0)).toString() }.getOrNull()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (openedByFallback(intent)) fallbackOpen() else AssistHandoff.take()?.let { use(it) }
        setContent {
            val s by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
            LatticeEdgeTheme(s.themeMode) { Panel() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (openedByFallback(intent)) { fallbackOpen(); return }
        // A second gesture while the panel is open brings that screen instead, and listens again.
        AssistHandoff.take()?.let { use(it); autoListened = false }
    }

    /**
     * True when Android started the panel through the `.assist.HexCoreVoiceService` alias: the assistant setting
     * still names HexCore but Android is not running its assistant service (RCA #1, -92 on the Pixel). Any app can
     * start an exported alias, so this path never starts the mic by itself and carries no screen.
     */
    private fun openedByFallback(i: Intent?): Boolean = i?.component?.className == FALLBACK_ALIAS

    private fun fallbackOpen() {
        autoListened = true
        micNote = FALLBACK_NOTE
        AssistTrace.step(this, "panel opened by fallback (assistant service not running)")
    }

    private fun openAssistantSettings() {
        for (i in AssistWords.settingsIntents()) {
            if (runCatching { startActivity(Intent(i).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
        }
    }

    @androidx.compose.runtime.Composable
    private fun Panel() {
        Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(InstrumentSpacing.lg), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("HexCore", style = MaterialTheme.typography.titleMedium)
                Text(ask.status ?: "No screen attached.", style = MaterialTheme.typography.bodySmall)
                // F2 (Chi 2026-12-19): the switch was off by default and only Settings could turn it on. One tap here.
                if (ask.blocks == null && ask.status == AssistWords.SWITCH_OFF) {
                    PillButton("Turn on screen reading", onClick = {
                        graph.appScope.launch {
                            // One-time warning (Chi 2026-12-19): the first tap explains, the next one turns it on.
                            if (!graph.settings.snapshot().warnedScreen && !screenWarnShown) {
                                screenWarnShown = true
                                micNote = dev.lattice.edge.WarnKind.SCREEN.body + " Tap the button again to turn it on."
                                return@launch
                            }
                            graph.settings.setWarnedScreen()
                            graph.settings.setScreenContextEnabled(true)
                            use(ScreenAsk(null, "Screen reading is on. Hold the power button again over the app you want read."))
                        }
                    }, filled = true)
                }
                // Chi 2026-12-20: the panel told her to say "use screenshot" but had no such button. Those two
                // switches are Android's; this opens the screen that holds them.
                if ((ask.blocks == null && ask.status?.contains(AssistWords.SETTINGS_HINT) == true) || pictureStatus?.contains(AssistWords.SETTINGS_HINT) == true) {
                    PillButton("Open assistant settings", onClick = { openAssistantSettings() }, filled = true)
                }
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
     * Hex Pilot spike (test): write a plan, one step per line, read the card, and approve THAT plan. The approval is the
     * plan's SHA-256 shown on the card; edit one word and the card needs approving again. Settings, Clock and Messages only;
     * never anything that sends, buys, deletes or posts, and never a private field. Debug builds, off until switched on here.
     */
    @androidx.compose.runtime.Composable
    private fun PilotSection() {
        if (!dev.lattice.edge.pilot.PilotGate.enabled(this) || !ask.pictureAllowed || ask.host == null || ask.host !in dev.lattice.edge.screen.PilotRules.SPIKE_APPS) return
        val s by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
        val port = ScreenGuard.pilot ?: return
        if (!s.pilotAllowed) {
            ToggleRow(
                "Let HexCore run a plan (test)",
                "You write the steps, read the plan card and approve that exact plan. HexCore flies to each button and taps it, in Settings, Clock or Messages only. Never anything that sends, buys, deletes or posts. Stop is always on screen.",
                checked = false,
                onChange = { v -> graph.appScope.launch { graph.settings.setPilotAllowed(v) } },
            )
            return
        }
        var text by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
        OutlinedTextField(
            value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("settings | tap | Network | expect: Internet") }, minLines = 2, maxLines = 8,
        )
        val parsed = androidx.compose.runtime.remember(text) {
            if (text.isBlank()) null else dev.lattice.edge.hexplan.PlanParser.parse("typed plan", text)
        }
        when (parsed) {
            null -> Text("One step per line: app | tap, open or back | name | expect: names on screen first", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            is dev.lattice.edge.hexplan.PlanParse.Error -> Text(parsed.words, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            is dev.lattice.edge.hexplan.PlanParse.Ok -> {
                val plan = parsed.plan
                Text("Plan card \u00b7 ${plan.steps.size} steps \u00b7 approval ${plan.shortHash()}", style = MaterialTheme.typography.titleSmall)
                plan.steps.forEachIndexed { i, st ->
                    val what = when (st.action) {
                        dev.lattice.edge.hexplan.PlanAction.OPEN -> "open"
                        dev.lattice.edge.hexplan.PlanAction.BACK -> "go back"
                        else -> "tap \"${st.target}\""
                    }
                    val app = dev.lattice.edge.hexplan.PlanParser.APPS.entries.first { it.value == st.app }.key
                    Text("${i + 1}. $app: $what" + if (st.expect.isNotEmpty()) " (first check: ${st.expect.joinToString(", ")})" else "", style = MaterialTheme.typography.bodySmall)
                }
                Text("Nothing else runs. If the screen is not what the plan expects, HexCore stops and asks again.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                PillButton("Approve this plan", onClick = { startPlan(port, plan, plan.hash()) }, filled = true)
            }
        }
    }

    private fun startPlan(port: dev.lattice.edge.pilot.PilotPort, plan: dev.lattice.edge.hexplan.HexPlan, approvedHash: String) {
        graph.appScope.launch {
            val theme = graph.settings.snapshot().themeMode
            // The panel closes first so the app is in view; then Hex flies and acts.
            kotlinx.coroutines.delay(CLOSE_BEFORE_FILL_MS)
            runCatching { port.runPlan(plan, approvedHash, theme) }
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
        /** The manifest alias Android starts when it names HexCore but is not running its assistant service. */
        const val FALLBACK_ALIAS = "dev.lattice.edge.assist.HexCoreVoiceService"
        const val FALLBACK_NOTE = "Screen reading is off: Android stopped HexCore's assistant link (this can happen after an app update). " +
            "To fix: Settings > Apps > Default apps > Digital assistant app, pick None, then Lattice Edge. Tap Listen or type."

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
