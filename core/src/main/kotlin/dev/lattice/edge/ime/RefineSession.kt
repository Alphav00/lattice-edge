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
    /** Text supplied by the host; null means the text comes from the field. */
    val input: String? = null,
    val scope: RefineScope = RefineScope.AUTO,
    /** Characters read on each side of the cursor. */
    val readChars: Int = 2000,
    /** The keyboard's own settings for this run: which chip it acts as, and what that chip may read. */
    val keyboard: KeyboardSettings = KeyboardSettings(),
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
 * What a rerun (Cycle) reuses, as one immutable record: prompt and action.
 * The host writes it only from a [RefineOutcome.Ready], so a refused or failed attempt can never
 * change what a rerun sends.
 */
data class RefineRun(
    val spec: PromptBuilder.Spec,
    val action: ImeAction,
    /** The host package the run was prepared for; a rerun for another host is refused. */
    val hostPackage: String? = null,
    /** The keyboard settings the run was prepared with, so a rerun sends the same prompt shape. */
    val keyboard: KeyboardSettings = KeyboardSettings(),
    /**
     * The context the host read for this run, placed where the run's chip says it goes; null when the
     * run reads nothing. Kept here so a rerun (Cycle) sends exactly what the first run sent.
     */
    val context: String? = null,
)

/** The result of preparing a rerun. */
sealed interface Rerun {
    data class Go(val request: RouteRequest) : Rerun
    /** The field is protected now, or belongs to another app. */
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
        // No context yet: the host reads it only once the run will start, then asks for the request again.
        val run = RefineRun(req.spec, req.action, port.hostPackage()?.takeIf { it.isNotBlank() }, req.keyboard)
        return RefineOutcome.Ready(source, text, request(run, text), fieldChars, scopeNote, run)
    }

    /**
     * The on-device request for [run] on [text]: the text fenced, and the run's context where its chip
     * says it goes ([KeyboardPrompt]). A host that read context after the gate calls this again with
     * [RefineRun.copy].
     */
    fun request(run: RefineRun, text: String): RouteRequest {
        val effSampling = KeyboardPrompt.sampling(run.spec, run.keyboard)
        val effThinking = KeyboardPrompt.thinking(run.spec, run.keyboard)
        val includeField = KeyboardPrompt.includesField(run.spec, run.keyboard)
        val userPayload = KeyboardPrompt.user(run.spec, text, includeField = includeField)
        val capText = if (includeField) text else userPayload
        val cap = RewriteCap.forRun(
            run.spec,
            capText,
            multiplier = effSampling.maxOutputMultiplier,
            floor = effSampling.maxOutputFloor,
        )
        return ImeRouterPolicy.request(
            KeyboardPrompt.system(run.spec, run.keyboard, run.context),
            userPayload,
            maxTokens = cap,
            choice = run.keyboard.modelChoice(),
            thinking = effThinking,
            options = KeyboardPrompt.options(run.spec, run.keyboard),
        )
    }

    /** A rerun of [run] on [text]. Gate 0 is asked again, and the field must still belong to the same app. */
    fun rerun(run: RefineRun, text: String, sensitivity: Sensitivity): Rerun {
        if (sensitivity == Sensitivity.SENSITIVE) return Rerun.Refused(SENSITIVE_REFUSAL)
        if (port.hostPackage()?.takeIf { it.isNotBlank() } != run.hostPackage) return Rerun.Refused(HOST_CHANGED)
        return Rerun.Go(request(run, text))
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

        /**
         * A short word for the Debug panel: which refusal, never the reason string and never any text.
         *
         * One word per cause, so the line says what happened. The field log showed "refused: refused"
         * because every cause the scope reader reports fell to one fallback word (#457). The fallback
         * word is "other", never "refused", so a line can never read "refused: refused".
         */
        fun refusalWord(reason: String): String = when (reason) {
            SENSITIVE_REFUSAL -> "sensitive"
            NO_FIELD -> "no_field"
            HOST_CHANGED -> "host_changed"
            // The scope reader's own reasons, by their words (#457). Same package, so no import.
            "Can't read this field" -> "unreadable"
            "Can't read the full sentence" -> "sentence_unreadable"
            "Nothing to refine" -> "nothing_to_refine"
            ScopeReader.SELECTION_TOO_LONG -> "selection_too_long"
            ScopeReader.SENTENCE_TOO_LONG -> "sentence_too_long"
            ScopeReader.TOO_LONG -> "too_long"
            else -> "other"
        }
    }
}
