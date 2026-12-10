package dev.lattice.edge.ime

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.lattice.edge.engine.OwuiModel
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
    var length by mutableStateOf(Length.SAME)
    var structuredJson by mutableStateOf(false)
    var scope by mutableStateOf(ScopePick.SENTENCE)
    var hasSelection by mutableStateOf(false)
    var langFrom by mutableStateOf("English")
    var langTo by mutableStateOf("Spanish")

    /** Engine choice (spec G3). Kept across sessions; not field data, so [clearFieldData] leaves it. */
    var engine by mutableStateOf(KeyboardEngine.DEVICE)
    /** The stored "allow cloud everywhere" flag, mirrored for the UI. The run reads the stored value itself. */
    var cloudEverywhere by mutableStateOf(false)
    /** The Open WebUI model picked for the keyboard, or null for the app's default. */
    var remoteModel by mutableStateOf<String?>(null)
    /** Models from the app's Open WebUI list; null until loaded. */
    var owuiModels by mutableStateOf<List<OwuiModel>?>(null)
    /** One line shown under the model picker when the list is not used (cloud closed here, or the load failed). */
    var modelsNote by mutableStateOf<String?>(null)
    /** True when some cloud permission is open for the current host app (flag or an enabled rule). HUD only. */
    var cloudOpen by mutableStateOf(false)
    /** The app's Private setting, read when the keyboard opens and on each run. When on, the keyboard stays on the phone. */
    var privateMode by mutableStateOf(false)
    /** True when the last model-list load failed; the keyboard then uses the app's default model. */
    var owuiModelsFailed by mutableStateOf(false)

    val candidates = mutableStateListOf<Candidate>()
    var index by mutableIntStateOf(0)
    var source by mutableStateOf<SourceRange?>(null)
    /** Length of the whole field when the scope read proved it (Debug panel only; never text). */
    var sourceFieldChars by mutableStateOf<Int?>(null)
    var streaming by mutableStateOf(false)
    var badge by mutableStateOf("")
    var cloudUsed by mutableStateOf(false)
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
        candidates.clear(); index = 0; source = null; sourceFieldChars = null; streaming = false; badge = ""; cloudUsed = false
        buffer = null; undo = null; query = ""; message = null; bufferMode = false
    }
}
