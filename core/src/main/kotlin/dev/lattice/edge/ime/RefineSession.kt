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
    /** A saved prompt may carry its own cloud permission; every other action is false. */
    val savedAllowsCloud: Boolean = false,
    /** Text supplied by the host; null means the text comes from the field. */
    val input: String? = null,
    val scope: RefineScope = RefineScope.AUTO,
    /** Characters read on each side of the cursor. */
    val readChars: Int = 2000,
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
        return RefineOutcome.Ready(source, text, request(req.spec, req.action, text, req.savedAllowsCloud), fieldChars, scopeNote)
    }

    /**
     * Builds the request for text the host already holds, such as a rerun of the same scope.
     * The cloud stays off unless a rule matches the host package and the action.
     */
    suspend fun request(
        spec: PromptBuilder.Spec,
        action: ImeAction,
        text: String,
        savedAllowsCloud: Boolean = false,
    ): RouteRequest {
        val pkg = port.hostPackage()?.takeIf { it.isNotBlank() }
        val cloud = pkg != null && ImeRouterPolicy.cloudAllowed(
            cloudRules(),
            pkg,
            action,
            savedAllowsCloud,
        )
        return ImeRouterPolicy.request(PromptBuilder.system(spec), PromptBuilder.user(spec, text), cloud)
    }

    /** Runs a prepared request. The router's own events pass through unchanged. */
    fun run(request: RouteRequest): Flow<RouterEvent> = router.run(request)

    companion object {
        /** Shown when Gate 0 marked the field sensitive. */
        const val SENSITIVE_REFUSAL = "This field is protected."

        /** Shown when the host no longer knows which field it is in. */
        const val NO_FIELD = "Can't locate text in this field"
    }
}
