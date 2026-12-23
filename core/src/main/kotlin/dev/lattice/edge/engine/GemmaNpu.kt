package dev.lattice.edge.engine

/**
 * NPU rules for the LiteRT-LM engine (#146), pure so they are tested on the JVM.
 *
 * - NPU-compiled models use their built-in sampler, so no custom sampler is sent when the loaded
 *   engine runs on the NPU (a GPU or CPU fallback still applies the chat's sampling settings).
 * - EdgeTPU firmware mismatches get their own message instead of the generic NPU one.
 * - An NPU init failure is remembered per model file and system build ([failureKey]), so later
 *   loads go straight to GPU until the file or the system build changes.
 */
object GemmaNpu {
    const val FIRMWARE_MESSAGE = "This NPU model needs a newer system update (EdgeTPU firmware)"
    const val SAMPLING_NOTE = "sampling settings not applied"
    const val SKIPPED_NOTE = "NPU skipped: it failed before on this model and system build"

    private val FIRMWARE_PATTERNS = listOf("edgetpu", "unsupported directive", "dispatch_op failed")

    /** True when a custom sampler may be sent to an engine loaded on [loaded] (null = CPU fallback). */
    fun samplerAllowed(loaded: GemmaBackend?): Boolean = loaded != GemmaBackend.NPU

    /** True when [message] (an error and its causes, joined) reads as an EdgeTPU firmware mismatch. */
    fun isFirmwareMismatch(message: String?): Boolean {
        val lower = message?.lowercase() ?: return false
        return FIRMWARE_PATTERNS.any { it in lower }
    }

    /**
     * The key an NPU init failure is stored under: file name, size and the system build
     * fingerprint. A new download, a different file or an OS update all give a new key.
     */
    fun failureKey(fileName: String, sizeBytes: Long, buildFingerprint: String): String =
        "${fileName.trim()}|$sizeBytes|${buildFingerprint.trim()}"

    /** True when NPU was asked for and it already failed for this exact [currentKey]. */
    fun skipNpu(wanted: GemmaBackend, storedKey: String?, currentKey: String): Boolean =
        wanted == GemmaBackend.NPU && !storedKey.isNullOrBlank() && storedKey == currentKey

    /**
     * The engine state once a model is loaded. [loaded] null = the CPU safety fallback, with
     * [cpuReason] saying why; [note] is a GPU-instead-of-NPU note (skipped or failed).
     */
    fun readyState(
        wanted: GemmaBackend,
        loaded: GemmaBackend?,
        cpuReason: String?,
        note: String?,
        speculative: Boolean = false,
    ): String = readyState(
        wanted = wanted,
        loaded = loaded,
        cpuReason = cpuReason,
        note = note,
        speculative = if (speculative) SpeculativeMode.ON else SpeculativeMode.OFF,
    )

    fun readyState(
        wanted: GemmaBackend,
        loaded: GemmaBackend?,
        cpuReason: String?,
        note: String?,
        speculative: SpeculativeMode,
    ): String {
        val label = when {
            loaded == GemmaBackend.GPU && speculative == SpeculativeMode.ON -> "GPU + MTP"
            loaded == GemmaBackend.GPU && speculative == SpeculativeMode.ADAPTIVE -> "GPU + MTP (adaptive)"
            else -> loaded?.toString()
        }
        return when {
            loaded == null -> "Ready on CPU (fallback from $wanted: ${cpuReason ?: "unknown error"})"
            loaded == GemmaBackend.NPU -> "Ready on NPU ($SAMPLING_NOTE)"
            note != null -> "Ready on $label ($note)"
            else -> "Ready on $label"
        }
    }
}
