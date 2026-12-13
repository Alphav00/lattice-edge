package dev.lattice.edge.ime

import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.data.ThemeMode
import dev.lattice.edge.gate.GateResult
import dev.lattice.edge.gate.MacroBundle
import dev.lattice.edge.gate.MacroBundleLoader
import dev.lattice.edge.gate.ZeroPlaceholderGate
import dev.lattice.edge.graph
import dev.lattice.edge.hash.sha256
import dev.lattice.edge.ime.data.CustomMacroEntity
import dev.lattice.edge.ime.data.SavedPromptEntity
import dev.lattice.edge.ime.views.DrawerActions
import dev.lattice.edge.ime.views.KeyboardActions
import dev.lattice.edge.ime.views.KeyboardRoot
import dev.lattice.edge.ui.MainActivity
import dev.lattice.edge.ui.theme.LatticeEdgeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/** System-wide 12-key macro & refine IME (docs/KEYBOARD_SPEC.md). */
class LatticeImeService : InputMethodService() {
    private val owner = ImeLifecycleOwner()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var controller: ImeController
    private var idleJob: Job? = null
    private var currentConfig by mutableStateOf(Configuration())
    private var currentThemeMode by mutableStateOf(ThemeMode.SYSTEM)

    override fun onCreate() {
        super.onCreate()
        owner.onCreate()
        currentConfig = Configuration(resources.configuration)
        scope.launch {
            graph.settings.flow.collect { s ->
                currentThemeMode = s.themeMode
                syncWindowTheme(s.themeMode, currentConfig)
            }
        }
        val port = FieldPortImpl({ currentInputConnection }, { FieldPortImpl.identity(currentInputEditorInfo) }, { controller.selection() })
        controller = ImeController(this, graph, scope, port, KeyWriter { currentInputConnection })
    }

    override fun onCreateInputView(): View {
        window?.window?.decorView?.let(owner::attachTo)
        syncWindowTheme(currentThemeMode, currentConfig)
        return ComposeView(this).apply {
            owner.attachTo(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val s by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings(themeMode = currentThemeMode))
                LaunchedEffect(s.themeMode, currentConfig) {
                    syncWindowTheme(s.themeMode, currentConfig)
                }
                CompositionLocalProvider(LocalConfiguration provides currentConfig) {
                    LatticeEdgeTheme(s.themeMode) { KeyboardRoot(controller.state, actions) }
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        currentConfig = Configuration(newConfig)
        syncWindowTheme(currentThemeMode, currentConfig)
    }

    override fun onEvaluateFullscreenMode() = false

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        controller.onStart(attribute)
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        currentConfig = Configuration(resources.configuration)
        syncWindowTheme(currentThemeMode, currentConfig)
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

    private fun syncWindowTheme(mode: ThemeMode, config: Configuration) {
        val canonical = mode.canonical()
        val isDark = when (canonical) {
            ThemeMode.INSTRUMENT_DARK, ThemeMode.AERO_2000 -> true
            ThemeMode.INSTRUMENT_LIGHT -> false
            else -> (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
        val w = window?.window ?: return
        val bg = when {
            canonical == ThemeMode.AERO_2000 -> 0xFF0B111A.toInt()
            isDark -> 0xFF0F1115.toInt()
            else -> 0xFFF7F8FA.toInt()
        }
        w.setBackgroundDrawable(ColorDrawable(bg))
        WindowCompat.getInsetsController(w, w.decorView).isAppearanceLightNavigationBars = !isDark
    }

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
            val titleGate = ZeroPlaceholderGate.validatePreDispatch(title, "ime.custom_prompt.title")
            if (titleGate is GateResult.HardStop) {
                controller.state.notice("Blocked by ${titleGate.failure.gateId}: ${titleGate.failure.message}")
                return
            }
            val bodyGate = ZeroPlaceholderGate.validatePreDispatch(body, "ime.custom_prompt.body")
            if (bodyGate is GateResult.HardStop) {
                controller.state.notice("Blocked by ${bodyGate.failure.gateId}: ${bodyGate.failure.message}")
                return
            }
            val now = System.currentTimeMillis()
            scope.launch {
                db.upsertPrompt(
                    SavedPromptEntity(
                        id = UUID.randomUUID().toString(),
                        title = title.take(80),
                        body = body.take(8000),
                        tags = "custom",
                        createdAt = now,
                        updatedAt = now,
                        sourceHash = sha256(body),
                    ),
                )
            }
        }
        override fun deletePrompt(p: SavedPromptEntity) {
            scope.launch {
                db.deletePrompt(p.id)
                controller.state.notice("Deleted \"${p.title}\"")
            }
        }
        override fun togglePromptPinned(p: SavedPromptEntity) {
            val now = System.currentTimeMillis()
            val nextPinned = !p.pinned
            scope.launch {
                val nextOrder = if (nextPinned) db.maxPinnedOrder() + 1 else 0
                db.setPromptPinned(p.id, nextPinned, nextOrder, now)
            }
        }
        override fun movePromptPin(p: SavedPromptEntity, delta: Int) {
            val now = System.currentTimeMillis()
            scope.launch {
                db.movePinnedPrompt(p.id, delta, now)
            }
        }
        override fun togglePromptCloud(p: SavedPromptEntity) {
            val now = System.currentTimeMillis()
            scope.launch {
                db.setPromptAllowCloud(p.id, !p.allowCloud, now)
            }
        }
        override fun deleteMacro(m: CustomMacroEntity) {
            scope.launch {
                db.deleteMacro(m.id)
                controller.state.customMacroIds = controller.state.customMacroIds - m.id
                controller.state.notice("Deleted macro \"${m.name}\"")
            }
        }
        override fun reorderMacro(m: CustomMacroEntity, newGridOrder: Int) {
            val now = System.currentTimeMillis()
            scope.launch {
                db.setMacroGridOrder(m.id, newGridOrder, now)
            }
        }
        override fun assignMacroSlot(m: CustomMacroEntity, slot: Int?) {
            val now = System.currentTimeMillis()
            scope.launch {
                db.assignMacroSlot(m.id, slot, now)
                controller.state.notice(slot?.let { "Routed \"${m.name}\" to slot ${it + 1}" } ?: "Cleared slot for \"${m.name}\"")
            }
        }
        override fun editPrompt(p: SavedPromptEntity) {
            requestHideSelf(0)
            startActivity(
                Intent(this@LatticeImeService, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_EDIT_PROMPT_ID, p.id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }
        override fun editMacro(m: CustomMacroEntity) {
            requestHideSelf(0)
            startActivity(
                Intent(this@LatticeImeService, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_EDIT_MACRO_ID, m.id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }
        override fun runSpec(spec: PromptBuilder.Spec, actionKey: String, toBuffer: Boolean) {
            touchIdle()
            val action = when (actionKey) { "TONE_LENGTH" -> ImeAction.ToneLength; "TRANSLATE" -> ImeAction.Translate; else -> ImeAction.MacroRun }
            val input = if (useBufferNext) controller.state.buffer.also { useBufferNext = false } else null
            scope.launch {
                val activeCustom = if (actionKey == "MACRO" && spec.custom.isEmpty() && controller.state.customMacroIds.isNotEmpty()) {
                    controller.customMacros().filter { it.id in controller.state.customMacroIds }
                } else {
                    spec.custom
                }
                val s = if (actionKey == "MACRO") spec.copy(custom = activeCustom) else spec
                controller.run(s, action, input = input, toBuffer = toBuffer)
            }
        }
        override fun apply() = controller.apply()
        override fun copyResult() = controller.copyResult()
        override fun cycle() { touchIdle(); controller.cycle() }
        override fun cancel() = controller.cancel()
        override fun savePrompt() = controller.savePrompt("Saved ${System.currentTimeMillis() % 100000}")
        override fun undo() = controller.undo()
        override fun insertBuffer() = controller.insertBuffer()
        override fun useBufferAsInput() { if (controller.state.buffer != null) { useBufferNext = true; controller.show(DrawerView.MACROS) } }
        override fun setCloudRule(action: String, enabled: Boolean) { controller.setCloudRule(action, enabled) }
        override fun toggleEngine() = controller.toggleEngine()
        override fun setCloudEverywhere(on: Boolean) = controller.setCloudEverywhere(on)
        override fun pickModel(id: String?) = controller.pickModel(id)
        override fun refreshModels() = controller.refreshModels()
        override val hostPackage get() = controller.hostPackage
    }
    private var useBufferNext = false

    /** Runtime entry point for loading signed 12-key macro bundles into the IME. */
    fun loadVerifiedMacroBundle(rawJson: String): GateResult<MacroBundle> =
        MacroBundleLoader.loadAndVerify(rawJson)

    private val actions = object : KeyboardActions {
        override fun onSwitchIme() {
            if (!switchToPreviousInputMethod()) {
                switchToNextInputMethod(false)
            }
        }
        override val showSwitchKey get() = shouldOfferSwitchingToNextInputMethod()
        override fun onRefine(a: RefineAction) {
            touchIdle()
            val action = ImeAction.Refine(a)
            controller.run(PromptBuilder.Spec(refine = a), action)
        }
        override fun drawer(): DrawerActions = drawer
        override fun customMacros() = drawer.customMacros()
    }
}
