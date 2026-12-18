package dev.lattice.edge.decision

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException

/** What Settings shows about the decision model. */
data class DecisionUi(
    /** Size in MB of the installed model file; null when none is installed. */
    val installedMb: Long? = null,
    /** The last Try it result, or why it did not run; null before one. */
    val note: String? = null,
    val testing: Boolean = false,
)

/** One finished Decide screen run, kept per tab so switching tabs shows that tab's last answer. */
data class DecideResult(
    val request: DecisionRequest,
    val answer: DecisionAnswer,
    val millis: Long,
    val photo: Boolean,
    /** Which run this is, so a late reason never lands on a newer answer. */
    val runId: Long = 0L,
    /** True while the background model is writing [reason]. */
    val reasoning: Boolean = false,
    /** One sentence from [DecideReason], or null when there is none. */
    val reason: String? = null,
    /** The headline [reason] explains; the screen hides the reason when the slider has flipped the verdict. */
    val reasonFor: String? = null,
)

/** The Decide screen's state. [photo] is the downscaled JPEG that would be judged; it is never written to storage. */
class DecideUi(
    val draft: DecideDraft = DecideDraft(),
    val photo: ByteArray? = null,
    val running: Boolean = false,
    val results: Map<DecideMode, DecideResult> = emptyMap(),
    val error: String? = null,
) {
    fun copy(
        draft: DecideDraft = this.draft,
        photo: ByteArray? = this.photo,
        running: Boolean = this.running,
        results: Map<DecideMode, DecideResult> = this.results,
        error: String? = this.error,
    ) = DecideUi(draft, photo, running, results, error)
}

/**
 * The app's one owner of the on-device decision model (the decide tool). The tool runner and the Settings
 * Try it button both go through [run], so the phone test exercises the same path an agent uses.
 */
class DecisionService(
    context: Context,
    private val modelsDir: File,
    private val scope: CoroutineScope,
    /** True in Private mode: a frame written then would outlive the turn, so it is not saved. */
    private val privateMode: suspend () -> Boolean = { false },
    /**
     * The on-device background model ([dev.lattice.edge.dream.BackgroundModel]): prompt in, text out, null when
     * none answers. Null here (tests, or no model wired) means the screen shows no reason line.
     */
    private val explain: (suspend (prompt: String, maxTokens: Int) -> String?)? = null,
    /** A description of the judged photo made on the phone (Gemini Nano), or null. Never leaves the phone. */
    private val describePhoto: (suspend (jpeg: ByteArray) -> String?)? = null,
) {
    private val app = context.applicationContext
    private val host = DecisionHost(
        modelFile = { DecisionModels.installed(modelsDir) },
        open = { file -> MediaPipeDecisionEngine.open(app, file) },
        onPhotoError = { t -> Log.w(TAG, "Photo decision failed: ${t.javaClass.simpleName}: ${t.message}") },
    )

    private val _state = MutableStateFlow(DecisionUi(installedMb = installedMb()))
    val state: StateFlow<DecisionUi> = _state.asStateFlow()

    // The Decide screen: the draft (last-used tab and every tab's inputs) is saved on each edit.
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _screen = MutableStateFlow(DecideUi(draft = DecideDraft.decode(prefs.getString(KEY_DRAFT, null))))
    val screen: StateFlow<DecideUi> = _screen.asStateFlow()

    /** An edit on the Decide screen (tab, situation, options, levels, threshold). */
    fun editDraft(change: (DecideDraft) -> DecideDraft) {
        // update{} because a run's result lands from a background thread; a keystroke must never be lost.
        val next = _screen.updateAndGet { it.copy(draft = change(it.draft), error = null) }.draft
        prefs.edit().putString(KEY_DRAFT, DecideDraft.encode(next)).apply()
    }

    /** The Decide screen is being opened: the threshold starts at 70% again; the rest of the draft stays. */
    fun openScreen() {
        val next = _screen.updateAndGet { it.copy(draft = it.draft.atOpen(), error = null) }.draft
        prefs.edit().putString(KEY_DRAFT, DecideDraft.encode(next)).apply()
    }

    /** Reset on the Decide screen: defaults for every input (the tab stays), no photo, no old answers. */
    fun resetScreen() {
        val next = _screen.updateAndGet {
            DecideUi(draft = it.draft.reset(), running = it.running)
        }.draft
        prefs.edit().putString(KEY_DRAFT, DecideDraft.encode(next)).apply()
    }

    /** Sets or clears the photo the next run judges (already downscaled JPEG bytes). */
    fun setPhoto(jpeg: ByteArray?, error: String? = null) {
        _screen.update { it.copy(photo = jpeg, error = error) }
    }

    /** The Decide screen was left: drop the photo from memory (drafts stay saved). */
    fun closeScreen() {
        _screen.update { it.copy(photo = null, error = null) }
    }

    /** Runs the current tab once. The answer replaces that tab's last one. */
    fun decideNow() {
        val ui = _screen.value
        if (ui.running) return
        val request = when (val r = DecideCheck.request(ui.draft, ui.photo != null)) {
            is DecideCheck.Result.Ok -> r.request
            is DecideCheck.Result.Bad -> { _screen.update { it.copy(error = r.message) }; return }
        }
        val mode = ui.draft.mode
        val photo = ui.photo
        _screen.update { it.copy(running = true, error = null) }
        scope.launch {
            try {
                when (val out = host.decide(request, photo)) {
                    is DecisionHost.ScreenRun.Done -> {
                        rememberFrame(request, out.answer)
                        val id = runCounter.incrementAndGet()
                        val result = DecideResult(request, out.answer, out.millis, photo != null, runId = id, reasoning = explain != null)
                        _screen.update { it.copy(running = false, results = it.results + (mode to result)) }
                        if (explain != null) scope.launch { explainResult(mode, result, ui.draft.threshold, photo) }
                    }
                    is DecisionHost.ScreenRun.Failed -> _screen.update { it.copy(running = false, error = out.message) }
                }
            } finally {
                _screen.update { if (it.running) it.copy(running = false) else it }
                host.armIdleRelease(scope)
            }
        }
    }

    private val runCounter = AtomicLong()

    /** The phone's description of [jpeg] for the reason prompt; null when there is none or it failed. */
    private suspend fun photoNote(jpeg: ByteArray): String? = try {
        describePhoto?.invoke(jpeg)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /**
     * Asks the background model for one sentence of reason for [result] as the screen shows it at [threshold].
     * Runs after the answer is already on screen, so the decision itself never waits for it. Everything stays on
     * the phone; nothing is logged but the background model's own counts.
     */
    private suspend fun explainResult(mode: DecideMode, result: DecideResult, threshold: Float, photo: ByteArray?) {
        val view = DecideView.of(result.answer, result.request, threshold)
        var reason: String? = null
        try {
            val note = photo?.let { photoNote(it) }
            reason = DecideReason.parse(explain?.invoke(DecideReason.prompt(result.request, view, note), DecideReason.MAX_TOKENS))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Decide reason failed: ${e.javaClass.simpleName}")
        } finally {
            // Also on a cancel (the scope ends, a new run starts): the card must not keep saying it is
            // finding a reason. update is not suspending, so this runs even while cancelled.
            val shown = reason
            _screen.update { ui ->
                val now = ui.results[mode]
                if (now?.runId != result.runId) ui
                else ui.copy(results = ui.results + (mode to now.copy(reasoning = false, reason = shown, reasonFor = shown?.let { view.headline })))
            }
        }
    }

    /**
     * Keeps the finished decision for later turns. The frame has no long situation text and never
     * holds a decision made in Private mode. A failed save never fails the run.
     */
    private suspend fun rememberFrame(request: DecisionRequest, answer: DecisionAnswer) {
        runCatching {
            if (privateMode()) return
            val frame = DecisionFrame.from(request, answer, System.currentTimeMillis()) ?: return
            saveFrame(frame)
        }
    }

    /**
     * The frame tool: the companion opens a decision, changes whether it may go to a cloud model, or
     * closes it with the outcome. The rules live in [FrameTool]; this only stores the result.
     */
    suspend fun frameTool(args: Map<String, String?>): String = runCatching {
        val result = FrameTool.run(args, frameJson(), System.currentTimeMillis())
        // Private mode: a frame written now would outlive the turn, so it is not saved.
        if (result.save && privateMode()) return@runCatching "Private mode is on. The decision frame was not saved."
        if (result.save && result.json != null) {
            prefs.edit().putString(KEY_FRAME, result.json).apply()
        }
        result.text
    }.getOrElse { "The decision frame is not available: ${it.message ?: it.javaClass.simpleName}" }

    private fun saveFrame(frame: DecisionFrame) {
        prefs.edit().putString(KEY_FRAME, frame.encode()).apply()
    }

    /** The open decision frame as stored JSON, or null. Never blocks: the prefs are already in memory. */
    fun frameJson(): String? = prefs.getString(KEY_FRAME, null)

    /** Runs one decide call; the text is the answer JSON or one sentence saying why nothing ran. */
    /** The decide tool and Try it; the idle release is armed after every call, a failed or cancelled one too. */
    suspend fun run(args: Map<String, String?>): String = host.runThenArm(args, scope)

    /** Runs a fixed sample decision through [run] and shows the answer in Settings. */
    fun tryIt() {
        scope.launch {
            _state.value = _state.value.copy(testing = true, note = null)
            val out = run(SAMPLE)
            _state.value = _state.value.copy(testing = false, note = out)
        }
    }

    /** The model file was added, replaced or deleted: drop the loaded engine and re-read the file. */
    fun modelChanged() {
        scope.launch {
            host.release()
            refresh()
        }
    }

    fun refresh() {
        _state.value = _state.value.copy(installedMb = installedMb())
    }

    /** Deletes the installed model from this phone. */
    fun delete() {
        scope.launch {
            host.release()
            runCatching { File(DecisionModels.dir(modelsDir), DecisionModels.FILE_NAME).delete() }
            _state.value = DecisionUi(installedMb = installedMb())
        }
    }

    private fun installedMb(): Long? = DecisionModels.installed(modelsDir)?.let { it.length() / 1_000_000 }

    private companion object {
        const val TAG = "Decide"
        const val PREFS = "lattice_decide"
        const val KEY_DRAFT = "draft"
        const val KEY_FRAME = "frame"

        val SAMPLE: Map<String, String?> = mapOf(
            "situation" to "I have 20 minutes before a meeting, I skipped lunch and I feel tired and hungry.",
            "options" to "eat: grab a quick snack or a sandwich now, food, lunch, hunger\n" +
                "work: keep working on the report, finish tasks, stay at the desk, no break\n" +
                "rest: close my eyes or take a short nap, sleep, relax, recharge",
        )
    }
}
