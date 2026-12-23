package dev.lattice.edge.ime

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.lattice.edge.ime.ai.NanoState

/** The six drawer views (spec 3.0). */
enum class DrawerView(val label: String) { LIBRARY("Library"), MACROS("Macros"), DIFF("Diff"), TONE("Tone"), TRANSLATE("Translate"), BUFFER("Buffer") }

enum class ScopePick { SENTENCE, SELECTION }

/** UI state only: no InputConnection here. Text fields are memory-only and cleared per spec 3.4 / 4.1. */
class ImeState {
    var sensitive by mutableStateOf(true)
    var drawerOpen by mutableStateOf(false)
    var view by mutableStateOf(DrawerView.MACROS)
    var query by mutableStateOf("")
    var macros by mutableStateOf(emptySet<Macro>())
    var customMacroIds by mutableStateOf(emptySet<String>())
    var tone by mutableStateOf(Tone.NEUTRAL)
    /** Built-in tones minus any hidden in KeyboardSettings; falls back to all tones if all are hidden. */
    var visibleTones by mutableStateOf<List<Tone>>(Tone.entries)
    var length by mutableStateOf(Length.SAME)
    var structuredJson by mutableStateOf(false)
    var scope by mutableStateOf(ScopePick.SENTENCE)
    var hasSelection by mutableStateOf(false)
    var langFrom by mutableStateOf("English")
    var langTo by mutableStateOf("Spanish")

    /** The app's Private setting, read when the keyboard opens and on each run. Every keyboard run stays on the phone either way. */
    var privateMode by mutableStateOf(false)

    val candidates = mutableStateListOf<Candidate>()
    /** crunch-v9 suggestion strip: reply chips and one action pill for the chat in front (ReplyStrip). */
    val replyChips = mutableStateListOf<String>()
    var replyAction by mutableStateOf<String?>(null)
    var replyActionPayload by mutableStateOf("")
    /** A chat thread exists for the app in front, so the strip shows its Suggest button. */
    var stripReady by mutableStateOf(false)
    var stripBusy by mutableStateOf(false)
    var index by mutableIntStateOf(0)
    var source by mutableStateOf<SourceRange?>(null)
    /** Length of the whole field when the scope read proved it (Debug panel only; never text). */
    var sourceFieldChars by mutableStateOf<Int?>(null)
    var streaming by mutableStateOf(false)
    var badge by mutableStateOf("")
    var lastSpec by mutableStateOf<PromptBuilder.Spec?>(null)
    var bufferMode by mutableStateOf(false)
    var buffer by mutableStateOf<String?>(null)
    var undo by mutableStateOf<UndoApproval?>(null)
    private var messageText by mutableStateOf<String?>(null)
    /** True when [message] is a confirmation such as "Copied", not a problem. Decides its colour. */
    var messageOk by mutableStateOf(false)
        private set
    /** The line under the keyboard. Setting it marks it as a problem; use [notice] for a confirmation. */
    var message: String?
        get() = messageText
        set(value) { messageText = value; messageOk = false }
    fun notice(text: String) { messageText = text; messageOk = true }
    var nano by mutableStateOf(NanoState.READY)
    var gemmaState by mutableStateOf("unknown")

    val visible: String? get() = candidates.getOrNull(index)?.text
    /** The visible candidate only when its stream finished with Done (spec 3.4: no Apply before Done). */
    val applyable: String? get() = candidates.getOrNull(index)?.takeIf { it.done }?.text
    /** Text the Diff deck compares with the source. A run that ended with no text and no Done shows no diff,
     *  not the whole source struck through. */
    val deckText: String? get() = candidates.getOrNull(index)?.takeIf { streaming || it.done || it.text.isNotEmpty() }?.text

    /** Clears every field-derived value (spec 4.1 switch to SENSITIVE, F9, F10). */
    fun clearFieldData() {
        candidates.clear(); index = 0; source = null; sourceFieldChars = null; streaming = false; badge = ""
        buffer = null; undo = null; query = ""; message = null; bufferMode = false
        replyChips.clear(); replyAction = null; replyActionPayload = ""; stripReady = false; stripBusy = false
    }
}
