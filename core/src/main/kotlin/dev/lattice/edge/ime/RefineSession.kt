package dev.lattice.edge.ime

import dev.lattice.edge.router.RouteRequest
import dev.lattice.edge.router.Router
import dev.lattice.edge.router.RouterEvent
import kotlinx.coroutines.flow.Flow

/**
 * Scope for one refine run.
 *
 * [AUTO] takes the selection when the field has one, and the whole message when it does not (#94).
 * [SENTENCE] always takes the sentence around the cursor or the selection.
 */
enum class RefineScope { AUTO, SENTENCE }

/**
 * One refine run, described without a single Android type.
 *
 * [sensitivity] is the result of Gate 0, computed by the host that owns the field. The session
 * refuses a sensitive field before it reads anything.
 */
data class RefineRequest(
    val sensitivity: Sensitivity,
    val spec: PromptBuilder.Spec,
    val action: ImeAction,
    /** Selection offsets in the field, or -1 when the host knows none. */
    val selectionStart: Int = -1,
    val selectionEnd: Int = -1,
    /**
     * The saved prompt's own cloud permission. Defaults, in one place:
     * this core type and [RefineSession.request] default to false (deny); the keyboard's
     * `ImeController.run` defaults to true because only a saved prompt can forbid the cloud
     * (it passes its own `allowCloud`); every built-in action leaves the decision to the rules and the flag.
     */
    val savedAllowsCloud: Boolean = false,
    /** Text supplied by the host; null means the text comes from the field. */
    val input: String? = null,
    val scope: RefineScope = RefineScope.AUTO,
    /** Characters read on each side of the cursor. */
    val readChars: Int = 2000,
    /** The engine the user chose on the keyboard. It never opens the cloud by itself. */
    val engine: KeyboardEngine = KeyboardEngine.DEVICE,
    /** The Open WebUI model the keyboard picked, or null for the app's default. */
    val remoteModel: String? = null,
)

/**
 * What the session needs from the host that owns the text.
 *
 * The keyboard writes through [FieldPort]. A selection action or an accessibility service can
 * implement the same contract over their own buffer or node.
 */
interface RefinePort : FieldPort {
    /** The selected text, or null when the host has no selection or cannot read it. */
    fun selected(): String?
    /** [n] characters before the cursor, or null when the host cannot read them. */
    fun before(n: Int): String?
    /** [n] characters after the cursor, or null when the host cannot read them. */
    fun after(n: Int): String?
    /** The package that owns the field, or null when the host does not know it. */
    fun hostPackage(): String?
}

/**
 * What a rerun (Cycle) reuses, as one immutable record: prompt, action and the saved prompt's flag.
 * The host writes it only from a [RefineOutcome.Ready], so a refused or failed attempt can never
 * change what a rerun sends. [engine] and [remoteModel] are what the run used (for logging);
 * they do not drive a rerun, which takes the engine selected now (see [RefineSession.rerun]).
 */
data class RefineRun(
    val spec: PromptBuilder.Spec,
    val action: ImeAction,
    val savedAllowsCloud: Boolean,
    val engine: KeyboardEngine,
    val remoteModel: String?,
    /** The host package the run was prepared for; a rerun for another host is refused. */
    val hostPackage: String? = null,
)

/** The result of preparing a rerun. */
sealed interface Rerun {
    data class Go(val request: RouteRequest) : Rerun
    /** Open WebUI is selected now but the cloud is closed for this app and action. */
    data class Refused(val reason: String) : Rerun
}

/** The result of preparing a run. */
sealed interface RefineOutcome {
    /**
     * The run may start. [source] is the range the candidate will replace, or null when the run
     * works on text the host supplied.
     */
    data class Ready(
        val source: SourceRange?,
        val text: String,
        val request: RouteRequest,
        /** Length of the whole field when the read proved it, else null (lengths only, never text). */
        val fieldChars: Int? = null,
        /** The line that tells the user how much text this run rewrites; null when there is no source range. */
        val scopeNote: String? = null,
        /** What a rerun (Cycle) reuses; written by the host only from a Ready outcome. */
        val run: RefineRun,
    ) : RefineOutcome

    /** The run must not start. [reason] is safe to show to the user. */
    data class Refused(val reason: String) : RefineOutcome
}

/**
 * The refine run, without a keyboard in it: gate, scope, prompt, engine.
 *
 * The keyboard, a selection action and an accessibility service all run the same run; only the
 * port differs. The session never writes to a field. It returns the range the candidate belongs
 * to, and the host mints the single-use approval in its own Apply handler.
 */
class RefineSession(
    private val port: RefinePort,
    private val router: Router,
    /** The stored "allow cloud everywhere" flag. Read on every run, never cached. */
    private val cloudEverywhere: suspend () -> Boolean = { false },
    /** The app's Private setting. Read on every run, never cached. When on, nothing reaches the cloud. */
    private val privateMode: suspend () -> Boolean = { false },
    /** Whether there is a model to ask, asked on every run. The host knows its own models. */
    private val hasRemoteModel: suspend () -> Boolean = { true },
    /** Kept last so existing callers can pass the rules as a trailing lambda. */
    private val cloudRules: suspend () -> List<CloudRule>,
) {
    /**
     * Checks the gate, reads the scope and builds the request. No engine is called here.
     *
     * A sensitive field is refused before the first read. A host that cannot locate its field is
     * refused too. A scope the host cannot read is refused with the reason from [ScopeReader].
     */
    suspend fun prepare(req: RefineRequest): RefineOutcome {
        if (req.sensitivity == Sensitivity.SENSITIVE) return RefineOutcome.Refused(SENSITIVE_REFUSAL)
        val editor = port.currentEditor() ?: return RefineOutcome.Refused(NO_FIELD)
        // Open WebUI picked while the cloud is closed: refuse before any text is read. A saved prompt marked
        // no-cloud is not refused: it stays on the phone (Chi's rule on #100), and its request is built private.
        // Private on is the user's own choice: Open WebUI picked runs on the phone, not refused.
        val savedOff = req.action is ImeAction.Saved && !req.savedAllowsCloud
        if (req.engine == KeyboardEngine.OWUI && !savedOff && !privateMode()) {
            if (!cloudAllowed(req.action, req.savedAllowsCloud)) return RefineOutcome.Refused(CLOUD_OFF_REFUSAL)
            // Open WebUI is chosen and the cloud is open, but there is no model to ask. The router
            // would answer from the phone without saying so, so the run is refused here instead.
            if (!hasRemoteModel()) {
                return RefineOutcome.Refused(NO_MODEL_REFUSAL)
            }
        }
        var fieldChars: Int? = null
        var scopeNote: String? = null
        val source: SourceRange? = if (req.input != null) null else {
            val hasSelection = req.selectionStart >= 0 && req.selectionEnd >= 0 && req.selectionStart != req.selectionEnd
            val sel = if (hasSelection) port.selected() else null
            val r = if (req.scope == RefineScope.AUTO && !hasSelection) {
                ScopeReader.whole(
                    before = port.before(req.readChars),
                    after = port.after(req.readChars),
                    requested = req.readChars,
                    rawStart = req.selectionStart,
                    rawEnd = req.selectionEnd,
                    editor = editor,
                )
            } else {
                ScopeReader.resolve(
                    selected = sel,
                    before = port.before(req.readChars),
                    after = port.after(req.readChars),
                    requested = req.readChars,
                    rawStart = req.selectionStart,
                    rawEnd = req.selectionEnd,
                    editor = editor,
                    sentenceOnly = req.scope == RefineScope.SENTENCE,
                )
            }
            when (r) {
                is ScopeReader.Result.Ok -> {
                    fieldChars = r.fieldChars
                    scopeNote = ScopeNote.line(r.range.text.length, r.fieldChars, r.wholeField, hasSelection && req.scope != RefineScope.SENTENCE, PromptBuilder.isRewrite(req.spec))
                    r.range
                }
                is ScopeReader.Result.Refused -> return RefineOutcome.Refused(r.reason)
            }
        }
        val text = req.input ?: source!!.text
        val run = RefineRun(req.spec, req.action, req.savedAllowsCloud, req.engine, req.remoteModel, port.hostPackage()?.takeIf { it.isNotBlank() })
        return RefineOutcome.Ready(source, text, request(run.spec, run.action, text, run.savedAllowsCloud, run.engine, run.remoteModel), fieldChars, scopeNote, run)
    }

    /** Gate 2 for this host and [action]: the flag, or a matching rule. False when the host package is unknown or Private is on. */
    suspend fun cloudAllowed(action: ImeAction, savedAllowsCloud: Boolean): Boolean {
        val pkg = port.hostPackage()?.takeIf { it.isNotBlank() } ?: return false
        return ImeRouterPolicy.cloudAllowed(cloudRules(), pkg, action, savedAllowsCloud, cloudEverywhere(), privateMode())
    }

    /**
     * Builds the request for text the host already holds, such as a rerun of the same scope.
     * The cloud stays off unless the allow-everywhere flag is on or a rule matches the host
     * package and the action. A denied cloud makes the request private whatever [engine] is.
     */
    suspend fun request(
        spec: PromptBuilder.Spec,
        action: ImeAction,
        text: String,
        savedAllowsCloud: Boolean = false,
        engine: KeyboardEngine = KeyboardEngine.DEVICE,
        remoteModel: String? = null,
    ): RouteRequest {
        val cloud = cloudAllowed(action, savedAllowsCloud)
        val cap = RewriteCap.forRun(spec, text)
        return ImeRouterPolicy.request(PromptBuilder.system(spec), PromptBuilder.user(spec, text), cloud, engine, remoteModel, maxTokens = cap)
    }

    /**
     * A rerun of [run] on [text] with the engine and model selected NOW ([engine], [remoteModel]),
     * not the ones the run used. The gate is evaluated now, with the flag and rules as they are now.
     * Open WebUI selected while the cloud is closed is refused, as in [prepare].
     */
    suspend fun rerun(run: RefineRun, text: String, engine: KeyboardEngine, remoteModel: String?, sensitivity: Sensitivity): Rerun {
        // Same Gate 0 as prepare, and the field must still belong to the host the run was prepared for.
        if (sensitivity == Sensitivity.SENSITIVE) return Rerun.Refused(SENSITIVE_REFUSAL)
        if (port.hostPackage()?.takeIf { it.isNotBlank() } != run.hostPackage) return Rerun.Refused(HOST_CHANGED)
        val savedOff = run.action is ImeAction.Saved && !run.savedAllowsCloud
        if (engine == KeyboardEngine.OWUI && !savedOff && !privateMode()) {
            if (!cloudAllowed(run.action, run.savedAllowsCloud)) return Rerun.Refused(CLOUD_OFF_REFUSAL)
            if (!hasRemoteModel()) return Rerun.Refused(NO_MODEL_REFUSAL)
        }
        return Rerun.Go(request(run.spec, run.action, text, run.savedAllowsCloud, engine, remoteModel))
    }

    /** Runs a prepared request. The router's own events pass through unchanged. */
    fun run(request: RouteRequest): Flow<RouterEvent> = router.run(request)

    companion object {
        /** Shown when Gate 0 marked the field sensitive. */
        const val SENSITIVE_REFUSAL = "This field is protected."

        /** A rerun for a field of another app is dropped; the host stays silent on this one. */
        const val HOST_CHANGED = "The field changed"

        /** Shown when the host no longer knows which field it is in. */
        const val NO_FIELD = "Can't locate text in this field"

        /** Shown when Open WebUI is picked but the cloud is closed for this app and action. */
        const val CLOUD_OFF_REFUSAL = "Cloud is off for this app and action"

        /** Shown when Open WebUI is picked but no model is set, neither in the keyboard nor as the app's default. */
        const val NO_MODEL_REFUSAL = "No Open WebUI model is set. Pick one in the model list or in Settings."

        /**
         * A short word for the Debug panel: which refusal, never the reason string and never any text.
         */
        fun refusalWord(reason: String): String = when (reason) {
            SENSITIVE_REFUSAL -> "sensitive"
            NO_FIELD -> "no_field"
            HOST_CHANGED -> "host_changed"
            CLOUD_OFF_REFUSAL -> "cloud_off"
            NO_MODEL_REFUSAL -> "no_model"
            else -> "refused"
        }
    }
}
