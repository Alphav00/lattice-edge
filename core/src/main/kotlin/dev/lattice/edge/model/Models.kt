package dev.lattice.edge.model

/** Who wrote a message in the shared conversation. */
enum class Role { SYSTEM, USER, ASSISTANT, TOOL }

/** The engines the router can choose between. */
enum class EngineId(val label: String, val local: Boolean) {
    NANO("Gemini Nano", local = true),
    GEMMA("LiteRT-LM", local = true),
    GGUF("GGUF Local", local = true),
    OWUI("Open WebUI", local = false),
}

/** Kinds of attachment a message may carry. Only images exist for now. */
enum class AttachmentKind { IMAGE }

/**
 * A file attached to a message (#149). Only an id: the bytes live in app storage and are looked up by the
 * app when an engine needs them, so this type never holds pixels and is cheap to copy and compare.
 */
data class Attachment(val id: String, val kind: AttachmentKind = AttachmentKind.IMAGE)

/** One message of the single shared conversation history (stored in Room on the device). */
data class ChatMsg(
    val role: Role,
    val content: String,
    val engine: EngineId? = null,
    /**
     * A SYSTEM message carrying Memory Store context, added by the Router for one engine only (never
     * stored). Engines put it after the system text, never instead of it (see LocalPrompt.system).
     */
    val memory: Boolean = false,
    /**
     * A SYSTEM message carrying the visible screen text (#123), added by the Router for one engine only
     * (never stored). Placed and kept like [memory]; the context budget trims it before anything else.
     */
    val screen: Boolean = false,
    /**
     * A stored row that came from, or was answered with, on-device screen text (#123). The Router drops it
     * from the history it sends to Open WebUI, so screen-derived content never reaches the cloud later.
     */
    val localOnly: Boolean = false,
    /** Files attached to this message (#149), by id. Images never reach a cloud engine ([ImageInput]). */
    val attachments: List<Attachment> = emptyList(),
    /**
     * A reply built on an image turn (#149). Set by the app on the assistant row that answers an image
     * message; the Router drops such a row from the history it sends to Open WebUI, whatever [localOnly] says.
     */
    val imageDerived: Boolean = false,
    /**
     * A SYSTEM message carrying summaries of older turns that no longer fit (CC.3), added by the Router for one
     * engine only (never stored). Placed and kept like [memory].
     */
    val summary: Boolean = false,
) {
    /** The number of image attachments. */
    val imageCount: Int get() = attachments.count { it.kind == AttachmentKind.IMAGE }

    /** True for a turn-only context block ([memory], [screen] or [summary]) that sits after the system text. */
    val isContextBlock: Boolean get() = memory || screen || summary
}

/** Streaming output of an engine. */
sealed interface ChatEvent {
    data class Token(val text: String) : ChatEvent
    data class Thinking(val text: String) : ChatEvent
    data class ToolCall(val id: String, val name: String, val argumentsJson: String) : ChatEvent
    data class ToolResult(val id: String, val name: String, val output: String) : ChatEvent
    data object Done : ChatEvent
    /** Engine accepted the request and is working (e.g. OWUI server-side tools); no text yet. */
    data class Working(val note: String) : ChatEvent
    data class Error(val message: String, val cause: Throwable? = null) : ChatEvent
}

enum class ParamType(val jsonType: String) {
    STRING("string"), INTEGER("integer"), NUMBER("number"), BOOLEAN("boolean"),
}

data class ToolParamSpec(
    val name: String,
    val type: ParamType,
    val description: String,
    val required: Boolean = true,
)

/**
 * Engine-neutral description of a tool.
 * [sideEffect] tools must be confirmed by the user in the app before they run.
 * [example] is the one short example call shown to the model (for example `get_time {}`).
 */
data class ToolSpec(
    val name: String,
    val description: String,
    val params: List<ToolParamSpec> = emptyList(),
    val sideEffect: Boolean = false,
    val example: String? = null,
)

/** Auto/Local/Remote segmented control in the chat screen. */
enum class RouteMode { AUTO, LOCAL, REMOTE }

/** What the user picked in the model picker. */
sealed interface ModelChoice {
    data object Auto : ModelChoice
    data class Local(val engine: EngineId) : ModelChoice
    data class Remote(val modelId: String) : ModelChoice

    fun encode(): String = when (this) {
        Auto -> "auto"
        is Local -> "local:${engine.name}"
        is Remote -> "remote:$modelId"
    }

    companion object {
        fun decode(s: String?): ModelChoice = when {
            s.isNullOrBlank() || s == "auto" -> Auto
            s.startsWith("local:") ->
                EngineId.entries.firstOrNull { it.name == s.removePrefix("local:") && it.local }
                    ?.let { Local(it) } ?: Auto
            s.startsWith("remote:") -> s.removePrefix("remote:").takeIf { it.isNotBlank() }
                ?.let { Remote(it) } ?: Auto
            else -> Auto
        }
    }
}
