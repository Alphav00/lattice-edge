package dev.lattice.edge.engine

/**
 * Where Gemma runs, as a user choice. CPU is not offered (#68): on the Pixel 10 it gave no first
 * token inside the fallback wait and is not worth the choice. The engine may still load on CPU
 * by itself when GPU or NPU initialisation fails; that is an internal safety net, not a setting.
 */
enum class GemmaBackend {
    GPU,
    NPU,
    ;

    companion object {
        val DEFAULT = GPU

        /**
         * Reads a stored setting. A missing value, an unknown value and "CPU" (stored by installs
         * that had CPU as the default or as a choice) all read as [DEFAULT]; never throws.
         */
        fun fromStored(raw: String?): GemmaBackend = entries.firstOrNull { it.name == raw } ?: DEFAULT
    }
}
