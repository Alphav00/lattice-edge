package dev.lattice.edge.engine

/**
 * What kind of failure a Gemma (LiteRT-LM) load or reply hit (#146). Pure, so the order of the
 * checks and the NPU failure memory are tested on the JVM.
 */
enum class GemmaFailure {
    MEMORY,
    GPU,
    FIRMWARE,
    NPU,
    NATIVE_LIBRARY,
    MODEL_FILE,
    NOT_FOUND,
    /** An NPU load said the model or an op is not supported; the message stays as it is. */
    UNSUPPORTED,
    /** The model wrote a tool call the LiteRT-LM parser rejects (RCA #4, Pixel 2026-12-19): shown as one plain line, never parser text. */
    TOOL_CALL,
    OTHER,
    ;

    /**
     * True when an NPU init failure of this kind should be remembered (see [GemmaNpu.failureKey]):
     * firmware, plugin or driver, native library and unsupported failures do not go away by
     * themselves. Out of memory and any other error may pass, so NPU is tried again next time.
     */
    val rememberForNpu: Boolean
        get() = this == FIRMWARE || this == NPU || this == NATIVE_LIBRARY || this == UNSUPPORTED

    companion object {
        /** "npu" not inside a longer word ("input"); "NPU_", "npu:" and "gemma-npu" still match. */
        private val NPU_WORD = Regex("(?<![a-z])npu(?![a-z])")

        /** [t] and its causes, joined, as the checks and the fallback message read them. */
        fun rawMessage(t: Throwable): String = generateSequence(t) { it.cause }
            .mapNotNull { it.message?.takeIf(String::isNotBlank) ?: it.javaClass.simpleName }
            .joinToString(" | ")

        /**
         * Classifies [t] for a load on [backend] (null = CPU or unknown). The order matters: memory,
         * then GPU/OpenCL, then the EdgeTPU firmware mismatch before the generic NPU branch.
         */
        fun classify(t: Throwable, backend: GemmaBackend?): GemmaFailure {
            val lower = rawMessage(t).lowercase()
            val linkError = t is UnsatisfiedLinkError
            return when {
                "failed to parse" in lower && ("tool call" in lower || "fc tool" in lower || "code block" in lower) -> TOOL_CALL
                t is OutOfMemoryError || "bad_alloc" in lower || "cannot allocate memory" in lower || "out of memory" in lower || "enomem" in lower ->
                    MEMORY
                "opencl" in lower || "cl_device" in lower || "cl_out_of" in lower || "libopencl" in lower ||
                    (backend == GemmaBackend.GPU && (linkError || "dlopen" in lower || "jni" in lower || "gpu" in lower)) ->
                    GPU
                GemmaNpu.isFirmwareMismatch(lower) -> FIRMWARE
                NPU_WORD.containsMatchIn(lower) || "htp" in lower || "qnn" in lower || "hexagon" in lower || "neuron" in lower ||
                    "literttops" in lower || "plugin" in lower ||
                    (backend == GemmaBackend.NPU && (linkError || "dlopen" in lower || "jni" in lower || "delegate" in lower)) ->
                    NPU
                linkError || "dlopen failed" in lower || "unsatisfiedlinkerror" in lower -> NATIVE_LIBRARY
                "unsupported or unknown file format" in lower || "invalid_argument" in lower || "flatbuffer" in lower ||
                    "magic" in lower || "corrupt" in lower || "truncated" in lower ||
                    "llmmetadata" in lower || "metadata not found" in lower ->
                    MODEL_FILE
                "no such file" in lower || "enoent" in lower -> NOT_FOUND
                backend == GemmaBackend.NPU && ("unsupported" in lower || "not supported" in lower) -> UNSUPPORTED
                else -> OTHER
            }
        }

        /** The message shown for [t]: a fixed text per kind, else the error's own message. */
        fun message(t: Throwable, backend: GemmaBackend?): String = when (classify(t, backend)) {
            MEMORY -> "Not enough memory to load model"
            GPU -> "GPU/OpenCL is unavailable or unsupported on this device"
            FIRMWARE -> GemmaNpu.FIRMWARE_MESSAGE
            NPU -> "NPU plugin or driver is unavailable on this device"
            NATIVE_LIBRARY -> "Native runtime library failed to load on this device"
            MODEL_FILE -> "Model file is corrupt or unsupported; re-download or import a valid .litertlm file"
            NOT_FOUND -> "Model file not found"
            TOOL_CALL -> "The model sent a broken tool call, so nothing was run or saved. Ask again, or say it a different way."
            UNSUPPORTED, OTHER -> t.message?.takeIf(String::isNotBlank) ?: t.javaClass.simpleName
        }
    }
}
