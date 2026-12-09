package dev.lattice.edge.engine

/**
 * Remembers that a flag-on engine init failed for a model and backend, so later reloads skip the flag
 * instead of paying a failed init each time. Cleared when the setting goes off; a different model or
 * backend is a different key and is tried again (#148).
 */
class SpeculativeFailureMemory {
    private var failed: Pair<String, GemmaBackend?>? = null

    @Synchronized fun blocked(mode: SpeculativeMode, modelPath: String, backend: GemmaBackend?): Boolean {
        if (mode == SpeculativeMode.OFF) failed = null
        return failed == (modelPath to backend)
    }

    @Synchronized fun remember(modelPath: String, backend: GemmaBackend?) {
        failed = modelPath to backend
    }
}
