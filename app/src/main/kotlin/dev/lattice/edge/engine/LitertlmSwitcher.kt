package dev.lattice.edge.engine

import dev.lattice.edge.data.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs a pick on the LiteRT-LM card's model list (#263) in the app's own scope, so leaving the
 * screen or rotating the phone never cuts a switch off half-way (PR 264 B1). One switch at a time.
 */
class LitertlmSwitcher(
    private val scope: CoroutineScope,
    private val gemma: GemmaEngine,
    private val settings: SettingsRepository,
    private val modelsDir: File,
    private val activeFile: suspend () -> File,
) {
    private val busy = AtomicBoolean(false)
    private val _switching = MutableStateFlow(false)
    /** True while a switch runs; the card's Load and Delete wait for it. */
    val switching: StateFlow<Boolean> = _switching.asStateFlow()
    private val _note = MutableStateFlow<String?>(null)
    /** Why the last pick was not used, or null. */
    val note: StateFlow<String?> = _note.asStateFlow()

    /** Starts a switch to [name] in models/. False when a switch or [exclusive] task runs (the tap is ignored). */
    fun pick(name: String): Boolean = exclusive {
        _note.value = try {
            switchTo(name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A settings-store or file error becomes a note, never an app crash (PR 264 n2).
            "Couldn't switch to $name: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /**
     * Runs [block] in the app's scope unless a switch or another exclusive task (Load, Delete) is
     * running; returns false then. One flag for all of them, set before anything starts (PR 264 n1).
     */
    fun exclusive(block: suspend () -> Unit): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        _switching.value = true
        _note.value = null
        scope.launch {
            try {
                block()
            } finally {
                _switching.value = false
                busy.set(false)
            }
        }
        return true
    }

    private suspend fun switchTo(name: String): String? {
        val file = File(modelsDir, name)
        val current = activeFile()
        if (!file.isFile || file.absolutePath == current.absolutePath) return null
        if (LiteRtModels.isNonChatBundle(file)) return "Couldn't load $name: it is a voice or decision model, not a chat model."
        // The cheap header check first, so a broken file never costs the working model (PR 264 M2).
        GemmaEngine.validateModelFile(file)?.let { return "Couldn't load $name: ${it.trimEnd('.')}." }
        val s = settings.snapshot()
        if (!ModelSwitch.loadsNow(s.choice)) {
            // Chat uses another engine now: only save the path; Gemma loads the new file when it is next used.
            gemma.release()
            settings.setLitertlmModelPath(file.absolutePath)
            return null
        }
        val result = ModelSwitch.run(
            previousPath = s.litertlmModelPath,
            newPath = file.absolutePath,
            wasLoaded = gemma.isLoaded,
            release = { gemma.release() },
            setPath = { settings.setLitertlmModelPath(it) },
            load = { gemma.load() },
        )
        val keptName = current.takeIf { it.isFile }?.name
        return ModelSwitch.note(name, result, keptName, keptLoaded = gemma.isLoaded)
    }
}
