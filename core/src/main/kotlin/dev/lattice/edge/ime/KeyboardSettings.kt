package dev.lattice.edge.ime

import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The keyboard's own settings (mockup artboard 1: "Model for keyboard runs").
 *
 * Everything a keyboard run needs that is not the user's text lives here: which engine answers, the
 * sampling the run uses, and what each chip sends. The keyboard never borrows the open chat's values
 * unless [useOpenChatSettings] is on (the switch is off by default, artboard 1).
 *
 * This is a value object: it holds no engine and no text, so it is safe to pass to the router and to
 * serialize into the settings store.
 */
@Serializable
data class KeyboardSettings(
    /** Which engine answers a keyboard run. Auto tries Gemma, then GGUF. Nano is never offered. */
    val engine: KeyboardEngine = KeyboardEngine.AUTO,
    /**
     * Borrow the open chat's sampling instead of [sampling]. Off by default: today the keyboard borrows
     * whatever chat is open, and a rewrite can run at temperature 1.0 (the Tighten bug).
     */
    val useOpenChatSettings: Boolean = false,
    /** The keyboard's own sampling, used unless [useOpenChatSettings] is on. */
    val sampling: KeyboardSampling = KeyboardSampling.DEFAULT,
    /** Thinking for a keyboard run. Off by default: thinking spends the short output cap on reasoning. */
    val thinking: Boolean = false,
    /**
     * How much of the page behind the keyboard a run may read, in characters (D4).
     * 1,200 as drawn; the code's own page cap was 8,000, so this is a real limit, not a label.
     */
    val pageContextChars: Int = 1_200,
    /** How much of the open chat a run may read, in characters (D4). 4,000 as drawn. */
    val chatContextChars: Int = 4_000,
    /** Apply the result to the field without waiting for the Diff view. Off by default. */
    val applyResultsRightAway: Boolean = false,
    /** Show "Reading page…", "Waiting for Gemma…" before the first word. On by default. */
    val showProgress: Boolean = true,
    /** Per-chip settings, keyed by chip name ("Tighten", "Polish", "Deconstruct"). */
    val chips: Map<String, ChipSettings> = emptyMap(),
    /** Saved tone lines, keyed by tone name. A tone with no entry uses its built-in line. */
    val toneLines: Map<String, String> = emptyMap(),
    /** Tone names the user hid. */
    val hiddenTones: Set<String> = emptySet(),
    /** The languages the Translate screen offers, in order. */
    val languages: List<String> = DEFAULT_LANGUAGES,
    /** The Translate instruction. */
    val translateInstruction: String = DEFAULT_TRANSLATE_INSTRUCTION,
    /** Translate reads the page and the open chat too. Off by default (artboard 3: "Off for Translate"). */
    val translateIncludeContext: Boolean = false,
    /** The keyboard-only prompt's own settings (artboard 4). */
    val prompt: PromptSettings = PromptSettings.DEFAULT,
) {
    /** The engine a run asks for. Nano is never in the list: the keyboard does not offer it (artboard 1). */
    fun modelChoice(): ModelChoice = when (engine) {
        KeyboardEngine.AUTO -> ModelChoice.Auto
        KeyboardEngine.GEMMA -> ModelChoice.Local(EngineId.GEMMA)
        KeyboardEngine.GGUF -> ModelChoice.Local(EngineId.GGUF)
    }

    /** The sampling for a run: the keyboard's own, or the chat's when the switch is on. */
    fun options(chat: GenerationOptions?): GenerationOptions? =
        if (useOpenChatSettings) chat else sampling.toOptions()

    /** The settings for one chip, or the built-in defaults when the user never edited it. */
    fun chip(name: String): ChipSettings = chips[name] ?: ChipSettings.defaultFor(name)

    /** The line a tone sends. A saved line wins over the built-in one; Neutral adds nothing. */
    fun toneLine(tone: Tone): String? {
        val saved = toneLines[tone.name]
        if (saved != null) return saved.ifBlank { null }
        return tone.fragment
    }

    /** The tones the screen shows: the built-in ten, minus the hidden ones, in the built-in order. */
    fun visibleTones(): List<Tone> = Tone.entries.filter { it.name !in hiddenTones }

    fun encode(): String = CODEC.encodeToString(serializer(), this)

    /**
     * This settings blob with every out-of-range value pulled back into range.
     *
     * The blob is one JSON string in the settings store, so it can hold a value the app never wrote:
     * a hand-edited file, a half-written write, or a version of the app that knew other bounds. Every
     * number here is clamped, so a corrupt blob cannot push an invalid value into a run.
     */
    fun normalized(): KeyboardSettings = copy(
        sampling = sampling.normalized(),
        pageContextChars = pageContextChars.coerceIn(MIN_CONTEXT_CHARS, MAX_CONTEXT_CHARS),
        chatContextChars = chatContextChars.coerceIn(MIN_CONTEXT_CHARS, MAX_CONTEXT_CHARS),
        chips = chips.mapValues { (_, c) -> c.normalized() },
        toneLines = toneLines.mapValues { (_, line) -> line.take(MAX_TONE_LINE_CHARS) },
        prompt = prompt.normalized(),
    )

    companion object {
        private val CODEC = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

        /** The smallest context a chip may read; 0 would mean "read nothing" without saying so. */
        const val MIN_CONTEXT_CHARS = 100

        /** The largest context a chip may read; past this the prompt costs more than the answer is worth. */
        const val MAX_CONTEXT_CHARS = 8_000

        /** A tone line is an instruction, not a document. */
        const val MAX_TONE_LINE_CHARS = 400

        /** Decodes a stored blob. Corrupt or unreadable JSON falls back to the defaults. */
        fun decode(s: String?): KeyboardSettings =
            s?.let { runCatching { CODEC.decodeFromString(serializer(), it) }.getOrNull() }?.normalized() ?: KeyboardSettings()
    }
}

/** The engine a keyboard run uses. Auto, Gemma, GGUF: the keyboard never offers Nano. */
@Serializable
enum class KeyboardEngine { AUTO, GEMMA, GGUF }

/** The keyboard's own sampling (artboard 1 sliders). */
@Serializable
data class KeyboardSampling(
    val temperature: Double = 0.2,
    val topK: Int = 40,
    val topP: Double = 0.90,
    /** The output cap as a multiple of the input, with a floor. 1.5 and 128, as drawn. */
    val maxOutputMultiplier: Double = 1.5,
    /** The floor for the output cap, in tokens. */
    val maxOutputFloor: Int = 128,
) {
    /** These values as engine options, clamped to the engine's ranges. */
    fun toOptions(): GenerationOptions = GenerationOptions(
        temperature = temperature,
        topK = topK,
        topP = topP,
    ).clamped()

    /** These values pulled into the drawn ranges; a NaN or an infinity falls back to the default. */
    fun normalized(): KeyboardSampling = copy(
        temperature = temperature.finiteOr(DEFAULT.temperature).coerceIn(MIN_TEMPERATURE, MAX_TEMPERATURE),
        topK = topK.coerceIn(MIN_TOP_K, MAX_TOP_K),
        topP = topP.finiteOr(DEFAULT.topP).coerceIn(MIN_TOP_P, MAX_TOP_P),
        maxOutputMultiplier = maxOutputMultiplier.finiteOr(DEFAULT.maxOutputMultiplier).coerceIn(MIN_MULTIPLIER, MAX_MULTIPLIER),
        maxOutputFloor = maxOutputFloor.coerceIn(MIN_OUTPUT_FLOOR, MAX_OUTPUT_FLOOR),
    )

    companion object {
        val DEFAULT = KeyboardSampling()

        const val MIN_TEMPERATURE = 0.0
        const val MAX_TEMPERATURE = 2.0
        const val MIN_TOP_K = 1
        const val MAX_TOP_K = 200
        const val MIN_TOP_P = 0.0
        const val MAX_TOP_P = 1.0
        const val MIN_MULTIPLIER = 0.5
        const val MAX_MULTIPLIER = 3.0
        const val MIN_OUTPUT_FLOOR = 32
        const val MAX_OUTPUT_FLOOR = 2_048
    }
}

/** A number that is not NaN and not infinite; otherwise [fallback]. */
private fun Double.finiteOr(fallback: Double): Double = if (isFinite()) this else fallback

/** Where the context block goes relative to the instruction (artboard 2: "Where context goes"). */
@Serializable
enum class ContextPlacement { BEFORE_INSTRUCTION, AFTER_INSTRUCTION }

/** What the keyboard does with a result (artboard 2: "Result"). */
@Serializable
enum class ResultMode { SHOW_DIFF, APPLY_NOW, COPY }

/** What a chip reads (artboard 2: "Your text"). */
@Serializable
enum class ChipScope { SELECTION_OR_FIELD, WHOLE_FIELD }

/**
 * One chip's settings (artboard 2, drawn for Tighten).
 *
 * The three rule switches are separate so the screen can turn one off without losing the others; the
 * built-in instruction is kept unless the user edits it.
 */
@Serializable
data class ChipSettings(
    /** The instruction the model is told to do. Empty means the built-in instruction. */
    val instruction: String = "",
    /** Rule: reply in the same language as the text. */
    val sameLanguage: Boolean = true,
    /** Rule: never make it longer than the original. */
    val neverLonger: Boolean = true,
    /** Rule: return only the rewritten text. */
    val resultOnly: Boolean = true,
    /** What the chip reads. */
    val scope: ChipScope = ChipScope.SELECTION_OR_FIELD,
    /** Read the page behind the keyboard. Off by default for Tighten and Polish. */
    val pageContext: Boolean = false,
    /** Read the open chat. Off by default. */
    val chatContext: Boolean = false,
    /** Where the context block goes. */
    val placement: ContextPlacement = ContextPlacement.BEFORE_INSTRUCTION,
    /** Use the keyboard's own engine and sampling instead of this chip's. */
    val useKeyboardDefaults: Boolean = true,
    /** What the keyboard does with the result. */
    val result: ResultMode = ResultMode.SHOW_DIFF,
) {
    /** This chip's values pulled into range; the instruction is cut to a length a prompt can carry. */
    fun normalized(): ChipSettings = copy(instruction = instruction.take(MAX_INSTRUCTION_CHARS))

    companion object {
        /** The defaults for a chip the user never edited. Deconstruct reads the page; the others read nothing. */
        fun defaultFor(name: String): ChipSettings = when (name) {
            "Deconstruct" -> ChipSettings(pageContext = true)
            else -> ChipSettings()
        }

        /** A chip's own instruction is one line of guidance, not a document. */
        const val MAX_INSTRUCTION_CHARS = 400
    }
}

/** The keyboard-only prompt's own settings (artboard 4). */
@Serializable
data class PromptSettings(
    /** The system prompt the run sends. */
    val systemPrompt: String = DEFAULT_PROMPT_SYSTEM,
    /** Send the field's text as well as the request. */
    val includeField: Boolean = true,
    /** Read the page behind the keyboard. */
    val pageContext: Boolean = false,
    /** Read the open chat. Off by default: the prompt does not see the chat unless asked. */
    val chatContext: Boolean = false,
    /** Use the keyboard's own engine and sampling instead of the prompt's. */
    val useKeyboardDefaults: Boolean = false,
    /** The prompt's own sampling, used unless [useKeyboardDefaults] is on. */
    val sampling: KeyboardSampling = PromptSettings.DEFAULT_SAMPLING,
    /** Thinking for the prompt run. Off by default. */
    val thinking: Boolean = false,
    /** What the keyboard does with the result. */
    val result: PromptResultMode = PromptResultMode.PREVIEW,
) {
    /** These values pulled into range; the prompt's own text is cut to a length a prompt can carry. */
    fun normalized(): PromptSettings = copy(
        systemPrompt = systemPrompt.take(MAX_SYSTEM_PROMPT_CHARS),
        sampling = sampling.normalized(),
    )

    companion object {
        /** The prompt's own sampling, as drawn (artboard 4): 0.7 / 64 / 0.95, capped at 512 tokens. */
        val DEFAULT_SAMPLING = KeyboardSampling(temperature = 0.7, topK = 64, topP = 0.95, maxOutputMultiplier = 1.0, maxOutputFloor = 512)

        val DEFAULT = PromptSettings()

        /** The keyboard-only prompt's system prompt is a few lines, not a document. */
        const val MAX_SYSTEM_PROMPT_CHARS = 2_000
    }
}

/** What the keyboard does with the prompt's result (artboard 4: "Result"). */
@Serializable
enum class PromptResultMode { INSERT, REPLACE, PREVIEW }
