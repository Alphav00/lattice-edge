package dev.lattice.edge.ime

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.view.inputmethod.EditorInfo
import dev.lattice.edge.AppGraph
import dev.lattice.edge.debug.TurnRecorder
import dev.lattice.edge.ime.ai.ImeEngines
import dev.lattice.edge.ime.data.CloudRuleEntity
import dev.lattice.edge.ime.data.CustomMacroEntity
import dev.lattice.edge.ime.data.ImeDatabase
import dev.lattice.edge.ime.data.SavedPromptEntity
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.router.FallbackWaits
import dev.lattice.edge.router.RouteRequest
import dev.lattice.edge.router.RouterEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.UUID

/** Orchestration: gate, scope read, routing, diff, apply. Owned by [LatticeImeService]. */
class ImeController(
    private val ctx: Context,
    private val graph: AppGraph,
    private val scope: CoroutineScope,
    private val port: FieldPortImpl,
    val keys: KeyWriter,
) {
    val state = ImeState()
    val db = ImeDatabase.get(ctx).dao()
    private val engines = ImeEngines(graph)
    /** The refine run without a keyboard in it: gate, scope, prompt, engine. */
    private val session = RefineSession(port, engines.router) {
        db.cloudRules().map { CloudRule(it.hostPackage, it.action, it.enabled) }
    }
    private val gemma = graph.gemma
    val writer = FieldWriter(port)
    private val prefs = ctx.getSharedPreferences("lattice_ime_views", Context.MODE_PRIVATE)
    private var job: Job? = null
    private var info: EditorInfo? = null
    private var neverAi: Set<String> = emptySet()
    /** Every field is SENSITIVE until the never-AI list has loaded (fail-closed). */
    private var neverAiLoaded = false

    init { scope.launch { reloadNeverAi() } }

    /** Call after any never_ai_packages change. Re-runs Gate 0 for the current field. */
    suspend fun reloadNeverAi() {
        neverAi = db.neverAi().toSet(); neverAiLoaded = true
        if (classify(info) != state.sensitive) onStart(info)
    }

    private fun classify(e: EditorInfo?): Boolean = !neverAiLoaded || SensitivityGate.classify(
        e?.inputType ?: 0, e?.imeOptions ?: 0, e != null, e?.packageName, neverAi,
    ) == Sensitivity.SENSITIVE
    private var selStart = -1
    private var selEnd = -1

    /** Gate 0, called from both onStartInput and onStartInputView. */
    fun onStart(editorInfo: EditorInfo?) {
        cancelRun(); writer.invalidate(); state.clearFieldData()
        info = editorInfo
        val a = editorInfo?.initialSelStart ?: -1
        val b = editorInfo?.initialSelEnd ?: -1
        selStart = minOf(a, b); selEnd = maxOf(a, b) // a selection can be reported backwards
        state.hasSelection = selStart >= 0 && selEnd > selStart
        state.sensitive = classify(editorInfo)
        if (state.sensitive) { state.drawerOpen = false; return }
        engines.nano.newSession()
        state.nano = engines.nano.state
        val pkg = editorInfo?.packageName
        state.view = prefs.getString(pkg ?: "", null)?.let { n -> DrawerView.entries.firstOrNull { it.name == n } } ?: DrawerView.MACROS
        scope.launch { refreshGemma() }
    }

    fun onFinish() { cancelRun(); writer.invalidate(); state.clearFieldData() }

    fun onSelection(newStart: Int, newEnd: Int) {
        selStart = minOf(newStart, newEnd); selEnd = maxOf(newStart, newEnd) // a selection can be reported backwards
        state.hasSelection = selStart >= 0 && selEnd > selStart
        if (!state.hasSelection && state.scope == ScopePick.SELECTION) state.scope = ScopePick.SENTENCE
    }

    fun show(view: DrawerView) {
        state.view = view; state.drawerOpen = true
        info?.packageName?.let { prefs.edit().putString(it, view.name).apply() }
    }

    private suspend fun refreshGemma() { state.gemmaState = if (gemma.available()) "ready" else "not downloaded" }

    suspend fun releaseModel() { gemma.release(); state.gemmaState = "unloaded" }

    private fun cancelRun() { job?.cancel(); job = null }

    /** Run [spec] on the scope (selection, else the whole message; Tone/Translate can pick the current sentence). */
    fun run(spec: PromptBuilder.Spec, action: ImeAction, savedAllowsCloud: Boolean = false, input: String? = null, toBuffer: Boolean = false) {
        if (classify(info)) { onStart(info); return } // re-check Gate 0 before any read
        val req = refineRequest(spec, action, savedAllowsCloud, input)
        lateinit var nextJob: Job
        nextJob = scope.launch {
            when (val outcome = session.prepare(req)) {
                is RefineOutcome.Refused -> state.message = outcome.reason
                is RefineOutcome.Ready -> {
                    cancelRun(); writer.invalidate()
                    job = nextJob
                    val src = outcome.source
                    state.candidates.clear(); state.index = 0; state.source = src; state.sourceFieldChars = outcome.fieldChars; state.lastSpec = spec
                    state.bufferMode = toBuffer || Macro.BUFFER_ONLY in spec.macros || input != null && src == null
                    state.message = null
                    // Say how much text this run uses (#94); a buffer run never replaces field text, so it gets no note.
                    if (!state.bufferMode) outcome.scopeNote?.let { state.notice(it) }
                    if (!state.bufferMode) show(DrawerView.DIFF)
                    stream(outcome.request)
                }
            }
        }
    }

    /** The run the keyboard asks for. The scope and the gate are decided here, the read is not. */
    private fun refineRequest(spec: PromptBuilder.Spec, action: ImeAction, savedAllowsCloud: Boolean, input: String?): RefineRequest {
        val forceSentence = state.scope == ScopePick.SENTENCE && state.view in setOf(DrawerView.TONE, DrawerView.TRANSLATE)
        return RefineRequest(
            sensitivity = if (classify(info)) Sensitivity.SENSITIVE else Sensitivity.NORMAL,
            spec = spec,
            action = action,
            selectionStart = selStart,
            selectionEnd = selEnd,
            savedAllowsCloud = savedAllowsCloud,
            input = input,
            scope = if (forceSentence) RefineScope.SENTENCE else RefineScope.AUTO,
            readChars = if (forceSentence) READ else WHOLE_READ,
        )
    }

    /** Cycle: rerun same prompt, keep up to 3 candidates. */
    fun cycle() {
        val spec = state.lastSpec ?: return
        val text = state.source?.text ?: return
        writer.invalidate()
        if (state.candidates.size >= 3) state.candidates.removeAt(0)
        job?.cancel()
        job = scope.launch { stream(session.request(spec, ImeAction.MacroRun, text)) }
    }

    private suspend fun stream(prepared: RouteRequest) {
        state.streaming = true
        // Debug panel (#83): timings and errors of the keyboard run; sizes only, never the text.
        graph.debugLog.add("ime_run", detail = state.source?.let { "source chars=${it.text.length}" + (state.sourceFieldChars?.let { f -> " of $f" } ?: "") } ?: "no source range")
        // Engine error text is cut short here: the keyboard's source text comes from other apps.
        val recorder = TurnRecorder(graph.debugLog, maxErrorChars = 80)
        var cand = Candidate()
        state.candidates.add(cand); state.index = state.candidates.lastIndex
        val slot = state.index
        try {
            // Gemma on NPU, or on its internal CPU fallback, needs a longer first-reply wait (#68);
            // every other engine keeps the policy's wait. If settings cannot be read, keep the default policy.
            val policy = try {
                FallbackWaits.forGemma(prepared.fallback, graph.settings.snapshot().backend, graph.gemma.onCpuFallback)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                prepared.fallback
            }
            session.run(prepared.copy(fallback = policy)).collect { ev ->
                val next = cand.on(ev)
                recorder.on(ev)
                if (next !== cand) { cand = next; state.candidates[slot] = cand }
                when (ev) {
                    is RouterEvent.Started -> { state.badge = "via ${ev.engine.label}"; state.cloudUsed = !ev.engine.local }
                    is RouterEvent.FellBack -> { state.badge = "via ${ev.to.label} (fallback from ${ev.from.label})"; state.cloudUsed = !ev.to.local }
                    is RouterEvent.Event -> (ev.event as? ChatEvent.Error)?.let { state.message = it.message }
                }
            }
        } finally {
            state.streaming = false
            state.nano = engines.nano.state
            if (state.bufferMode && cand.done && cand.text.isNotEmpty()) { state.buffer = cand.text }
        }
    }

    /** Apply handler: the only place a DiffApproval is minted (spec 4.4). */
    fun apply() {
        if (state.streaming || state.bufferMode) return
        val shown = state.candidates.getOrNull(state.index)
        val c = state.applyable ?: run {
            // Say why on every tap, and how to keep the text (#83).
            state.message = ApplyFeedback.blocked(shown)
            logApply(if (shown == null) "no result" else "not finished", shown?.text)
            return
        }
        when (val r = writer.apply(writer.approve(c, state.source), c)) {
            is WriteResult.Applied -> { state.undo = r.undo; state.candidates.clear(); state.drawerOpen = false; clearNotice(); logApply("applied", c) }
            is WriteResult.Refused -> {
                state.message = ApplyFeedback.refused(r.reason)
                logApply("refused: ${r.reason}", c)
            }
            WriteResult.Undone -> Unit
        }
    }

    /** One Debug panel line per Apply tap: the outcome and text lengths, never the text (#83). */
    private fun logApply(outcome: String, result: String?) {
        graph.debugLog.add("ime_apply", detail = "$outcome; source chars=${state.source?.text?.length ?: 0}, result chars=${result?.length ?: 0}")
    }

    /** Copies the result on screen to the clipboard, finished or not, so it can always be kept (#83). */
    fun copyResult() {
        val text = ApplyFeedback.copyable(state.candidates.getOrNull(state.index))
        if (text == null) { state.message = ApplyFeedback.nothingToCopy(state.streaming); return }
        val clip = ClipData.newPlainText("Lattice Edge result", text)
        // Keeps the text out of the system clipboard preview on Android 13 and later.
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        val clipboard = ctx.getSystemService(ClipboardManager::class.java)
        val ok = clipboard != null && runCatching { clipboard.setPrimaryClip(clip) }.isSuccess
        if (ok) state.notice("Copied. Paste it where you want it.") else state.message = "Couldn't copy"
        graph.debugLog.add("ime_copy", detail = "${if (ok) "copied" else "failed"}; result chars=${text.length}, finished=${state.applyable != null}")
    }

    fun undo() {
        when (val r = writer.undo(state.undo)) { is WriteResult.Refused -> state.message = r.reason; else -> Unit }
        state.undo = null
    }

    fun cancel() { cancelRun(); writer.invalidate(); state.candidates.clear(); state.source = null; state.drawerOpen = false; clearNotice() }

    /** Drops a confirmation line such as the scope note; an error or refusal message stays. */
    private fun clearNotice() { if (state.messageOk) state.message = null }

    /** Insert via Diff: empty source range at the cursor, buffer as candidate (spec 3.7). */
    fun insertBuffer() {
        val b = state.buffer ?: return
        val ed = FieldPortImpl.identity(info) ?: return
        if (selStart < 0) { state.message = "Can't locate text in this field"; return }
        writer.invalidate()
        state.bufferMode = false
        state.source = SourceRange(selEnd, selEnd, "", ed)
        state.candidates.clear(); state.candidates.add(Candidate(b, done = true)); state.index = 0; state.badge = "buffer"
        show(DrawerView.DIFF)
    }

    fun savePrompt(title: String) {
        val spec = state.lastSpec ?: return
        val body = PromptBuilder.system(spec) + "\n\n{{text}}"
        val now = System.currentTimeMillis()
        scope.launch { db.upsertPrompt(SavedPromptEntity(UUID.randomUUID().toString(), title, body, "", null, false, false, 0, 0, now, now, 0, sha256(body))) }
        state.notice("Saved")
    }

    fun runSaved(p: SavedPromptEntity) {
        scope.launch { db.markUsed(p.id, System.currentTimeMillis()) }
        run(PromptBuilder.Spec(savedBody = p.body), ImeAction.Saved(p.id), savedAllowsCloud = p.allowCloud)
    }

    suspend fun customMacros(): List<CustomMacro> = db.customMacros().first().map { CustomMacro(it.id, it.name, it.fragment, it.gridOrder) }

    fun addCustomMacro(name: String, fragment: String) = scope.launch {
        val now = System.currentTimeMillis()
        db.upsertMacro(CustomMacroEntity(UUID.randomUUID().toString(), name.take(80), fragment.take(2000), db.maxMacroOrder() + 1, now, now, sha256(fragment)))
        prefs.edit().putInt(MACRO_SET_VERSION, prefs.getInt(MACRO_SET_VERSION, 1) + 1).apply()
    }

    fun setCloudRule(action: String, enabled: Boolean) = scope.launch {
        val pkg = info?.packageName ?: return@launch
        db.upsertRule(CloudRuleEntity("$pkg|$action", pkg, action, enabled, System.currentTimeMillis()))
    }

    val hostPackage: String? get() = info?.packageName

    companion object {
        const val READ = 2000
        /** Each side of the cursor for a whole-message run; over ScopeReader.WHOLE_MAX in all is refused, never cut (#94). */
        const val WHOLE_READ = ScopeReader.WHOLE_MAX + 2
        const val MACRO_SET_VERSION = "macroSetVersion"
    }
}
