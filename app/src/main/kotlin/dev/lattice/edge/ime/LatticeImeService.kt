package dev.lattice.edge.ime

import android.content.ComponentCallbacks2
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import dev.lattice.edge.graph
import dev.lattice.edge.ime.data.SavedPromptEntity
import dev.lattice.edge.ime.views.DrawerActions
import dev.lattice.edge.ime.views.KeyboardActions
import dev.lattice.edge.ime.views.KeyboardRoot
import dev.lattice.edge.ui.theme.LatticeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/** System-wide keyboard (docs/KEYBOARD_SPEC.md). */
class LatticeImeService : InputMethodService() {
    private val owner = ImeLifecycleOwner()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var controller: ImeController
    private var idleJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        owner.onCreate()
        val port = FieldPortImpl({ currentInputConnection }, { FieldPortImpl.identity(currentInputEditorInfo) })
        controller = ImeController(this, graph, scope, port, KeyWriter({ currentInputConnection }))
    }

    override fun onCreateInputView(): View {
        window.window?.decorView?.let(owner::attachTo)
        return ComposeView(this).apply {
            owner.attachTo(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { LatticeTheme { KeyboardRoot(controller.state, actions) } }
        }
    }

    override fun onEvaluateFullscreenMode() = false

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        controller.onStart(attribute)
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        controller.onStart(info)
        owner.onStartInputView()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        controller.onFinish()
        owner.onFinishInputView()
        super.onFinishInputView(finishingInput)
    }

    override fun onWindowHidden() { owner.onWindowHidden(); super.onWindowHidden() }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        controller.onSelection(newSelStart, newSelEnd)
    }

    @Deprecated("Deprecated in Java")
    override fun onTrimMemory(level: Int) {
        @Suppress("DEPRECATION") super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) scope.launch { controller.releaseModel() }
    }

    override fun onDestroy() { owner.onDestroy(); scope.cancel(); super.onDestroy() }

    /** Idle TTL: release Gemma 5 min after the last keyboard AI run (spec 4.2). */
    private fun touchIdle() {
        idleJob?.cancel()
        idleJob = scope.launch { delay(5 * 60_000L); controller.releaseModel() }
    }

    private val drawer = object : DrawerActions {
        private val db get() = controller.db
        override fun show(v: DrawerView) = controller.show(v)
        override fun prompts(q: String) = db.searchPrompts(q)
        override fun customMacros() = db.customMacros()
        override fun cloudRules() = db.cloudRulesFlow()
        override fun runSaved(p: SavedPromptEntity) { touchIdle(); controller.runSaved(p) }
        override fun newCustomPrompt(title: String, body: String) {
            val now = System.currentTimeMillis()
            scope.launch { db.upsertPrompt(SavedPromptEntity(UUID.randomUUID().toString(), title.take(80), body.take(8000), "custom", null, false, false, 0, 0, now, now, 0, sha256(body))) }
        }
        override fun runSpec(spec: PromptBuilder.Spec, actionKey: String, toBuffer: Boolean) {
            touchIdle()
            val action = when (actionKey) { "TONE_LENGTH" -> ImeAction.ToneLength; "TRANSLATE" -> ImeAction.Translate; else -> ImeAction.MacroRun }
            val input = if (useBufferNext) controller.state.buffer.also { useBufferNext = false } else null
            scope.launch {
                val s = if (actionKey == "MACRO") spec.copy(custom = emptyList()) else spec
                controller.run(s, action, input = input, toBuffer = toBuffer)
            }
        }
        override fun apply() = controller.apply()
        override fun cycle() { touchIdle(); controller.cycle() }
        override fun cancel() = controller.cancel()
        override fun savePrompt() = controller.savePrompt("Saved ${System.currentTimeMillis() % 100000}")
        override fun undo() = controller.undo()
        override fun insertBuffer() = controller.insertBuffer()
        override fun useBufferAsInput() { if (controller.state.buffer != null) { useBufferNext = true; controller.show(DrawerView.MACROS) } }
        override fun setCloudRule(action: String, enabled: Boolean) { controller.setCloudRule(action, enabled) }
        override val hostPackage get() = controller.hostPackage
    }
    private var useBufferNext = false

    private val actions = object : KeyboardActions {
        override fun onChar(c: String) = controller.keys.char(c)
        override fun onBackspace() = controller.keys.backspace()
        override fun onEnter() = controller.keys.enter(currentInputEditorInfo)
        override fun onSwitchIme() { switchToNextInputMethod(false) }
        override val showSwitchKey get() = shouldOfferSwitchingToNextInputMethod()
        override fun onRefine(a: RefineAction) {
            touchIdle()
            val action = ImeAction.Refine(a)
            controller.run(PromptBuilder.Spec(refine = a), action)
        }
        override fun drawer(): DrawerActions = drawer
    }
}
