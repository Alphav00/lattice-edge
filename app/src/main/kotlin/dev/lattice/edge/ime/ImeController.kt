package dev.lattice.edge.ime

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.view.inputmethod.EditorInfo
import dev.lattice.edge.AppGraph
import dev.lattice.edge.debug.TurnRecorder
import dev.lattice.edge.defense.GateStrike
import dev.lattice.edge.defense.Threat
import dev.lattice.edge.ime.ai.ImeEngines
import dev.lattice.edge.ime.data.CloudRuleEntity
import dev.lattice.edge.ime.data.CustomMacroEntity
import dev.lattice.edge.ime.data.ImeDatabase
import dev.lattice.edge.ime.data.SavedPromptEntity
import dev.lattice.edge.ime.data.toCloudRule
import dev.lattice.edge.hash.sha256
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.router.FallbackWaits
import dev.lattice.edge.router.RouteRequest
import dev.lattice.edge.router.RouterEvent
import dev.lattice.edge.screen.FieldSnapshot
import dev.lattice.edge.screen.FieldTurn
import dev.lattice.edge.screen.ScreenContextBlocks
import dev.lattice.edge.screen.ScreenDenyList
import dev.lattice.edge.screen.ScreenPrep
import dev.lattice.edge.screen.rewritesWholeField
import dev.lattice.edge.screen.withFieldContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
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
    /** Keyboard cloud settings: engine, model pick and the allow-everywhere flag. Cloud is off by default. */
    private val cloudPrefs = ctx.getSharedPreferences(CLOUD_PREFS, Context.MODE_PRIVATE)
    /** The refine run without a keyboard in it: gate, scope, prompt, engine. */
    private val session = RefineSession(
        port, engines.router,
        cloudRules = { db.cloudRules().map { it.toCloudRule() } },
        // Read from the store on every run, so turning it off takes effect on the next run.
        cloudEverywhere = { cloudPrefs.getBoolean(CLOUD_EVERYWHERE, false) },
        // The app's Private setting, read on every run: when on, nothing the keyboard sends reaches the cloud.
        privateMode = { graph.settings.snapshot().privateMode },
        // Is there a model to ask? The keyboard's pick, or the app's default. The pick counts even when the
        // model list could not be loaded: the refusal must not blame a missing model for a failed list.
        hasRemoteModel = { !state.remoteModel.isNullOrBlank() || !graph.settings.snapshot().owuiModel.isNullOrBlank() },
    )
    /** What Cycle reruns. Written only from a Ready outcome, so a refused attempt never changes it. */
    private var lastRun: RefineRun? = null
    /** The job of the streaming run that went out non-private; cleared only by that same job. */
    @Volatile private var cloudJob: Job? = null
    private var rulesCache: List<CloudRule> = emptyList()
    init {
        scope.launch {
            db.cloudRulesFlow().collect { rows ->
                rulesCache = rows.map { it.toCloudRule() }
                recomputeCloudOpen()
            }
        }
        state.engine = KeyboardEngine.decode(cloudPrefs.getString(CLOUD_ENGINE, null))
        state.cloudEverywhere = cloudPrefs.getBoolean(CLOUD_EVERYWHERE, false)
        state.remoteModel = cloudPrefs.getString(CLOUD_MODEL, null)?.takeIf { it.isNotBlank() }
    }
    private val gemma = graph.gemma
    val writer = FieldWriter(port)
    private val prefs = ctx.getSharedPreferences("lattice_ime_views", Context.MODE_PRIVATE)
    /** The current run; cleared when a run is replaced. */
    @Volatile private var job: Job? = null
    /** Decides which run may clear `state.streaming` (#290). */
    private val streamOwner = StreamingOwner()
    private var info: EditorInfo? = null
    private var neverAi: Set<String> = emptySet()
    /** Every field is SENSITIVE until the never-AI list has loaded (fail-closed). */
    private var neverAiLoaded = false

    init {
        // One source for the never-AI list: a block or an unblock applies to the next field, also
        // while the keyboard is open (Settings and the strike-back AppFunctions write the same table).
        scope.launch {
            db.neverAiFlow().collect { list ->
                neverAi = list.toSet(); neverAiLoaded = true
                if (classify(info) != state.sensitive) onStart(info)
            }
        }
    }

    /** Private turning on mid-run stops a run that went out non-private, as a rule or flag change does. */
    init {
        scope.launch {
            graph.settings.flow.map { it.privateMode }.distinctUntilChanged().collect { private ->
                refreshPrivateMode()
                if (private) stopCloudRunIfClosed()
            }
        }
    }

    private fun classify(e: EditorInfo?): Boolean = !neverAiLoaded || SensitivityGate.classify(
        e?.inputType ?: 0, e?.imeOptions ?: 0, e != null, e?.packageName, neverAi,
    ) == Sensitivity.SENSITIVE
    private var selStart = -1
    private var selEnd = -1

    /** True once onUpdateSelection has reported since the last onStart: EditorInfo's initial selection is only a hint. */
    private var selReported = false

    /**
     * The absolute selection last reported by onUpdateSelection, or null when none has arrived since the last onStart.
     * EditorInfo.initialSel* is not used here: on a re-show it can be stale, and the unknown-offset re-read
     * (RangeWindow.anchor) must not be confirmed by a stale selection.
     */
    fun selection(): Pair<Int, Int>? = if (selReported && selStart >= 0) selStart to selEnd else null

    /** Gate 0, called from both onStartInput and onStartInputView. */
    fun onStart(editorInfo: EditorInfo?) {
        cancelRun(); writer.invalidate(); state.clearFieldData()
        info = editorInfo
        recomputeCloudOpen()
        scope.launch { refreshPrivateMode() }
        val a = editorInfo?.initialSelStart ?: -1
        val b = editorInfo?.initialSelEnd ?: -1
        selStart = minOf(a, b); selEnd = maxOf(a, b) // a selection can be reported backwards
        selReported = false
        state.hasSelection = selStart >= 0 && selEnd > selStart
        state.sensitive = classify(editorInfo)
        if (state.sensitive) { state.drawerOpen = false; return }
        engines.nano.newSession()
        state.nano = engines.nano.state
        val pkg = editorInfo?.packageName
        state.view = prefs.getString(pkg ?: "", null)?.let { n -> DrawerView.entries.firstOrNull { it.name == n } } ?: DrawerView.MACROS
        scope.launch { refreshGemma() }
    }

    fun onFinish() { cancelRun(); writer.invalidate(); state.clearFieldData(); selStart = -1; selEnd = -1; selReported = false; state.hasSelection = false }

    fun onSelection(newStart: Int, newEnd: Int) {
        selStart = minOf(newStart, newEnd); selEnd = maxOf(newStart, newEnd) // a selection can be reported backwards
        selReported = true
        state.hasSelection = selStart >= 0 && selEnd > selStart
        if (!state.hasSelection && state.scope == ScopePick.SELECTION) state.scope = ScopePick.SENTENCE
    }

    fun show(view: DrawerView) {
        state.view = view; state.drawerOpen = true
        info?.packageName?.let { prefs.edit().putString(it, view.name).apply() }
    }

    private suspend fun refreshGemma() { state.gemmaState = if (gemma.available()) "ready" else "not downloaded" }

    suspend fun releaseModel() { gemma.release(); state.gemmaState = "unloaded" }

    private fun cancelRun() { job?.cancel(); job = null; streamOwner.clear(); state.streaming = false }

    /** Stops the run on screen when a system agent calls the strike-back function. Main thread. */
    fun stopRunByDefense() {
        cancelRun()
        state.message = "Stopped: security action"
    }

    /**
     * One strike for the Status row, by word only: never the field text, never the host package.
     * Null means the refusal was not a control denial (a moved field, a missing model), so it is
     * not a strike.
     */
    private fun logStrike(threat: Threat?) {
        if (threat == null) return
        GateStrike.log(threat) { kind, detail -> graph.debugLog.add(kind, detail = detail) }
    }

    /**
     * Run [spec] on the scope (selection, else the whole message; Tone/Translate can pick the current sentence).
     * [savedAllowsCloud] is the saved prompt's own cloud flag: true for every action but a saved prompt that has it off.
     */
    fun run(spec: PromptBuilder.Spec, action: ImeAction, savedAllowsCloud: Boolean = true, input: String? = null, toBuffer: Boolean = false) {
        // Re-check Gate 0 before any read. The refusal is a real denial, so the Status row shows it.
        if (classify(info)) { logStrike(Threat.SENSITIVE_FIELD_READ); onStart(info); return }
        val req = refineRequest(spec, action, savedAllowsCloud, input)
        val infoAtTap = info
        // The new run owns `job` from the moment it starts, so onStart/onFinish cancel it while it waits on the gate.
        cancelRun()
        lateinit var nextJob: Job
        nextJob = scope.launch(start = CoroutineStart.LAZY) {
            refreshPrivateMode()
            // A protected field gets no context block: no read, no block. Gate 0 again, as for any other read.
            if (classify(info)) { logStrike(Threat.SENSITIVE_FIELD_READ); onStart(info); return@launch }
            when (val outcome = session.prepare(req)) {
                is RefineOutcome.Refused -> {
                    state.message = outcome.reason
                    // Every refusal is logged, as a word and never as text.
                    val word = RefineSession.refusalWord(outcome.reason)
                    graph.debugLog.add("ime_run", detail = "refused: " + word + "; " + ImeRouterPolicy.logWords(false, state.engine, state.privateMode))
                    // A cloud refusal is a real denial: the Status row shows it as a strike.
                    logStrike(GateStrike.ofRunWord(word))
                    // The switch and the model picker are one tap away in the Buffer tab's cloud section.
                    if (outcome.reason == RefineSession.CLOUD_OFF_REFUSAL || outcome.reason == RefineSession.NO_MODEL_REFUSAL) {
                        show(DrawerView.BUFFER)
                    }
                }
                is RefineOutcome.Ready -> {
                    // The field moved on while the gate was read: drop the run before anything is sent.
                    if (info !== infoAtTap || classify(info)) return@launch
                    // Read the field only once the run will start, and not for a whole-field rewrite: the
                    // block would only repeat the text.
                    val field = if (req.rewritesWholeField()) null else fieldContext()
                    writer.invalidate()
                    val src = outcome.source
                    lastRun = outcome.run
                    state.candidates.clear(); state.index = 0; state.source = src; state.sourceFieldChars = outcome.fieldChars; state.lastSpec = spec
                    state.bufferMode = toBuffer || Macro.BUFFER_ONLY in spec.macros || input != null && src == null
                    state.message = null
                    // Say how much text this run uses (#94); a buffer run never replaces field text, so it gets no note.
                    if (!state.bufferMode) outcome.scopeNote?.let { state.notice(it) }
                    if (!state.bufferMode) show(DrawerView.DIFF)
                    stream(outcome.request.withFieldContext(field))
                }
            }
        }
        job = nextJob
        nextJob.start()
    }

    /**
     * The focused field and the selection as a context block, or null when the field is empty or the
     * screen rules refuse it. Same rules as screen text: the never-AI list, this app, the deny list, a
     * sensitive field, the per-app SCREEN rule for the cloud, and Private mode.
     */
    private suspend fun fieldContext(): ScreenContextBlocks? {
        if (!neverAiLoaded) return null // fail closed until the never-AI list is loaded
        val e = info ?: return null
        val selected = port.selected()
        val field = port.before(FIELD_READ).orEmpty() + selected.orEmpty() + port.after(FIELD_READ).orEmpty()
        if (field.isBlank()) return null
        val s = graph.settings.snapshot()
        val deny = s.screenDenyList?.let { ScreenDenyList.parse(it) } ?: ScreenDenyList.DEFAULT
        val snapshot = FieldSnapshot(
            hostPackage = e.packageName,
            inputType = e.inputType,
            imeOptions = e.imeOptions,
            fieldText = field,
            selectedText = selected,
        )
        return when (val p = FieldTurn.prepare(snapshot, neverAi, ctx.packageName, deny, rulesCache, s.privateMode)) {
            is ScreenPrep.Refused -> {
                graph.debugLog.add("ime_context", detail = "refused: " + p.reason.logWord)
                // The gate refused the field itself: one strike, by word only.
                logStrike(GateStrike.of(p.reason))
                null
            }
            is ScreenPrep.Ready -> p.blocks.takeIf { !it.local.isEmpty }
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
            engine = state.engine,
            remoteModel = effectiveModel(),
        )
    }

    /** Cycle: rerun same prompt, keep up to 3 candidates. */
    fun cycle() {
        val run = lastRun ?: return
        val src = state.source ?: return
        // Gate 0 before the gate read. A refusal is a strike the Status row must show.
        if (classify(info)) { logStrike(Threat.SENSITIVE_FIELD_READ); onStart(info); return }
        writer.invalidate()
        val infoAtTap = info
        val pkgAtTap = hostPackage
        // cancelRun also clears streaming: the old run's finally must not speak for the new one.
        cancelRun()
        lateinit var next: Job
        next = scope.launch(start = CoroutineStart.LAZY) {
            // The engine and model are the ones selected now; the run only supplies prompt, action and saved flag.
            refreshPrivateMode()
            val sens = if (classify(info)) Sensitivity.SENSITIVE else Sensitivity.NORMAL
            when (val r = session.rerun(run, src.text, state.engine, effectiveModel(), sens)) {
                is Rerun.Refused -> {
                    val word = RefineSession.refusalWord(r.reason)
                    // A moved-on field is dropped silently for the user; the Debug panel still sees it.
                    if (r.reason == RefineSession.HOST_CHANGED) {
                        graph.debugLog.add("ime_run", detail = "refused: " + word + "; " + ImeRouterPolicy.logWords(false, state.engine, state.privateMode))
                        return@launch
                    }
                    state.message = r.reason
                    graph.debugLog.add("ime_run", detail = "refused: " + word + "; " + ImeRouterPolicy.logWords(false, state.engine, state.privateMode))
                    // A cloud refusal is a real denial: the Status row shows it as a strike.
                    logStrike(GateStrike.ofRunWord(word))
                    if (r.reason == RefineSession.CLOUD_OFF_REFUSAL || r.reason == RefineSession.NO_MODEL_REFUSAL) show(DrawerView.BUFFER)
                }
                is Rerun.Go -> {
                    // Same field, same app, still not sensitive, and not cancelled while the gate was read.
                    ensureActive()
                    if (info !== infoAtTap || state.source !== src || hostPackage != pkgAtTap || classify(info)) return@launch
                    if (state.candidates.size >= 3) state.candidates.removeAt(0)
                    stream(r.request)
                }
            }
        }
        job = next
        next.start()
    }

    private suspend fun stream(prepared: RouteRequest) {
        state.streaming = true
        val me = currentCoroutineContext().job
        streamOwner.begin(me)
        if (!prepared.private) cloudJob = me
        // Debug panel (#83): timings and errors of the keyboard run; sizes only, never the text.
        graph.debugLog.add(
            "ime_run",
            detail = (state.source?.let { "source chars=${it.text.length}" + (state.sourceFieldChars?.let { f -> " of $f" } ?: "") } ?: "no source range") +
                "; " + ImeRouterPolicy.logWords(!prepared.private, state.engine, state.privateMode, prepared.maxTokens),
        )
        engines.owuiModel = (prepared.choice as? ModelChoice.Remote)?.modelId
        // Routed to Open WebUI: show the cloud glyph now, before the router or any engine runs (spec 4.3).
        state.cloudUsed = prepared.mode == RouteMode.REMOTE && !prepared.private
        // Engine error text is cut short here: the keyboard's source text comes from other apps.
        val recorder = TurnRecorder(graph.debugLog, maxErrorChars = 80, loadMsOf = graph::engineLoadMs)
        var cand = Candidate()
        state.candidates.add(cand); state.index = state.candidates.lastIndex
        val slot = state.index
        // The keyboard can run Gemma: a dream holding it is cancelled first (brief F2).
        graph.dreamLease.chatStarted()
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
                    is RouterEvent.Started -> { state.badge = "via ${ev.engine.label}" + owuiNote(prepared, ev); state.cloudUsed = !ev.engine.local }
                    is RouterEvent.FellBack -> { state.badge = "via ${ev.to.label} (fallback from ${ev.from.label})"; state.cloudUsed = !ev.to.local }
                    is RouterEvent.Event -> (ev.event as? ChatEvent.Error)?.let { state.message = it.message }
                    is RouterEvent.ContextTrimmed -> Unit
                }
            }
        } finally {
            graph.dreamLease.chatEnded()
            // Only the run that still owns the flag may clear it; a cancelled run can finish after the
            // next run started, and clearing it then would put the deck back on a per-token diff (#290).
            if (streamOwner.end(me)) state.streaming = false
            if (cloudJob === me) cloudJob = null
            state.nano = engines.nano.state
            if (state.bufferMode && cand.done && cand.text.isNotEmpty()) { state.buffer = cand.text }
        }
    }

    /**
     * When Open WebUI was chosen but the answer comes from the phone, the header says so (spec 4.3).
     * The router's own reason is the truth: it knows the phone was offline or Open WebUI could not be reached.
     */
    private fun owuiNote(prepared: RouteRequest, ev: RouterEvent.Started): String {
        if (prepared.private || prepared.mode != RouteMode.REMOTE) return ""
        if (!ev.engine.local) return ""
        // Open WebUI is still in the order: it is tried after this engine, so nothing is said yet.
        if (ev.decision.order.contains(EngineId.OWUI)) return ""
        val why = ev.decision.reason
        return when {
            // The router's "offline" is the phone's network, not the server.
            why.contains("offline") -> " · phone offline"
            why.contains("Open WebUI paused") -> " · Open WebUI paused"
            why.contains("health check failed") -> " · OWUI not reachable"
            else -> ""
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
        when (val r = writer.undo(state.undo)) {
            // Every refusal is logged, as a word and never as text.
            is WriteResult.Refused -> { state.message = r.reason; graph.debugLog.add("ime_apply", detail = "undo refused: " + r.reason) }
            else -> Unit
        }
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
        scope.launch { db.upsertPrompt(SavedPromptEntity(id = UUID.randomUUID().toString(), title = title, body = body, createdAt = now, updatedAt = now, sourceHash = sha256(body))) }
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
        stopCloudRunIfClosed()
    }

    /** HUD state: is any cloud permission open for the current host app (flag, or an enabled rule)? */
    private fun recomputeCloudOpen() {
        val pkg = info?.packageName
        state.cloudOpen = pkg != null && ImeRouterPolicy.cloudOpenFor(rulesCache, pkg, cloudPrefs.getBoolean(CLOUD_EVERYWHERE, false), state.privateMode)
    }

    /** Reads the app's Private setting into the keyboard state (chip, Debug words) and updates the HUD. */
    private suspend fun refreshPrivateMode() {
        state.privateMode = graph.settings.snapshot().privateMode
        recomputeCloudOpen()
    }

    /** Cancels a running keyboard run that went out as non-private once its permission is gone. */
    private suspend fun stopCloudRunIfClosed() {
        val run = lastRun ?: return
        val cj = cloudJob ?: return
        if (!cj.isActive || cj !== job) return
        if (session.cloudAllowed(run.action, run.savedAllowsCloud)) return
        if (cj !== job) return // a newer run took over while the gate was read
        cancelRun()
        state.message = "Stopped: cloud was turned off"
        // The cloud gate closed a run that was already out: a real cloud denial.
        logStrike(Threat.CLOUD_LEAK)
    }

    val hostPackage: String? get() = info?.packageName

    /** The model pick the keyboard uses, or null for the app's default. The pick is the user's own choice, so it is kept even when the model list could not be loaded. */
    private fun effectiveModel(): String? = state.remoteModel

    fun toggleEngine() = setEngine(if (state.engine == KeyboardEngine.OWUI) KeyboardEngine.DEVICE else KeyboardEngine.OWUI)

    /** Remembers the choice. Choosing Open WebUI never opens the cloud; the permission gate decides on each run. */
    fun setEngine(e: KeyboardEngine) {
        state.engine = e
        cloudPrefs.edit().putString(CLOUD_ENGINE, e.name).apply()
        graph.debugLog.add("ime_cloud", detail = "engine=${e.logWord}")
        if (e == KeyboardEngine.OWUI) refreshModels()
    }

    /** The one stored flag behind "Allow cloud everywhere". The caller has already shown the confirmation. */
    fun setCloudEverywhere(on: Boolean) {
        state.cloudEverywhere = on
        cloudPrefs.edit().putBoolean(CLOUD_EVERYWHERE, on).putLong(CLOUD_EVERYWHERE_AT, System.currentTimeMillis()).apply()
        graph.debugLog.add("ime_cloud", detail = "allow everywhere=${if (on) "on" else "off"}")
        recomputeCloudOpen()
        if (!on) scope.launch { stopCloudRunIfClosed() }
    }

    /** [id] null means the app's default model. */
    fun pickModel(id: String?) {
        state.remoteModel = id
        cloudPrefs.edit().apply { if (id == null) remove(CLOUD_MODEL) else putString(CLOUD_MODEL, id) }.apply()
    }

    /** Loads the app's Open WebUI model list. An empty or failed load means the app's default model is used. */
    fun refreshModels() {
        scope.launch {
            // No contact with the server unless cloud is open for this host app (flag, or an enabled rule).
            val pkg = info?.packageName
            val rules = db.cloudRules().map { it.toCloudRule() }
            val isPrivate = graph.settings.snapshot().privateMode
            state.privateMode = isPrivate
            if (pkg == null || !ImeRouterPolicy.cloudOpenFor(rules, pkg, cloudPrefs.getBoolean(CLOUD_EVERYWHERE, false), isPrivate)) {
                state.modelsNote = "Cloud is off for this app: the run stays on the phone."
                return@launch
            }
            if (state.owuiModels != null && !state.owuiModelsFailed) { state.modelsNote = null; return@launch }
            try {
                val list = graph.owui.listModels()
                state.owuiModels = list
                state.owuiModelsFailed = list.isEmpty()
                state.modelsNote = if (list.isEmpty()) MODELS_UNAVAILABLE else null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.owuiModelsFailed = true
                state.modelsNote = MODELS_UNAVAILABLE
            }
        }
    }

    companion object {
        const val READ = 2000
        /** Characters read on each side of the cursor for the context block; a window, not the whole field. */
        const val FIELD_READ = 1200
        /** Each side of the cursor for a whole-message run; over ScopeReader.WHOLE_MAX in all is refused, never cut (#94). */
        const val WHOLE_READ = ScopeReader.WHOLE_MAX + 2
        const val MACRO_SET_VERSION = "macroSetVersion"
        const val MODELS_UNAVAILABLE = "Model list unavailable: the keyboard keeps the model it has."
        /** The keyboard's own cloud settings file, shared with the strike-back AppFunctions. */
        const val CLOUD_PREFS = "lattice_ime_cloud"
        const val CLOUD_ENGINE = "engine"
        const val CLOUD_MODEL = "owui_model"
        const val CLOUD_EVERYWHERE = "allow_everywhere"
        const val CLOUD_EVERYWHERE_AT = "allow_everywhere_at"
    }
}
