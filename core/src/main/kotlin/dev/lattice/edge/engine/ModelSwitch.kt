package dev.lattice.edge.engine

import kotlinx.coroutines.CancellationException

/**
 * Switches the LiteRT-LM chat model without losing a working one (#263).
 *
 * A phone cannot hold two 2.5-3 GB models, so the old model is released before the new one loads.
 * If the new one then fails, the previous path is put back and, when the previous model had been
 * loaded, it is loaded again, so chat keeps the model that worked. Pure control flow over the
 * given steps, so it is unit-tested on the JVM.
 */
object ModelSwitch {
    sealed interface Result {
        /** The new model loaded and its path is saved. */
        data object Switched : Result

        /**
         * The new model failed with [reason]; the previous path is back. [restored] is true when the
         * previous model was loaded again, and [restoreError] says why that reload failed, if it did.
         */
        data class Reverted(val reason: String, val restored: Boolean, val restoreError: String? = null) : Result
    }

    /**
     * @param previousPath the saved path before the switch ("" when none was set).
     * @param newPath the file the user picked.
     * @param wasLoaded true when a model was loaded before the switch; only then is it reloaded on failure.
     * @param release frees the loaded model.
     * @param setPath saves the chat model path.
     * @param load loads the model at the saved path and returns null on success or the failure message.
     */
    suspend fun run(
        previousPath: String,
        newPath: String,
        wasLoaded: Boolean,
        release: suspend () -> Unit,
        setPath: suspend (String) -> Unit,
        load: suspend () -> String?,
    ): Result {
        release()
        setPath(newPath)
        val failure: String = attempt(load) ?: return Result.Switched
        // The failed load may have left a half-built engine; free it before going back.
        release()
        setPath(previousPath)
        if (!wasLoaded) return Result.Reverted(failure, restored = false)
        val restoreError = attempt(load)
        return Result.Reverted(failure, restored = restoreError == null, restoreError = restoreError)
    }

    /** Runs [load]; a thrown error becomes its message, a cancellation is rethrown. */
    private suspend fun attempt(load: suspend () -> String?): String? = try {
        load()
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        t.message ?: t.javaClass.simpleName
    }
}
