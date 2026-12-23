package dev.lattice.edge.ime

import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.router.RouteRequest

/** What the keyboard is running, for the Debug panel (`ime_run`) and for saved prompts. */
sealed interface ImeAction {
    val key: String
    data class Refine(val a: RefineAction) : ImeAction { override val key get() = a.name }
    data object MacroRun : ImeAction { override val key = "MACRO" }
    data object ToneLength : ImeAction { override val key = "TONE_LENGTH" }
    data object Translate : ImeAction { override val key = "TRANSLATE" }
    /** Screen text read by Val (#123). */
    data object Screen : ImeAction { override val key = "SCREEN" }
    data class Saved(val id: String) : ImeAction { override val key get() = "SAVED:$id" }
}

/** Wraps the :core Router for the keyboard: tools always off, every run on the phone. */
object ImeRouterPolicy {
    /** One keyboard run: on-device only (private), no tools, never stored as a chat. */
    fun request(
        system: String,
        user: String,
        maxTokens: Int? = null,
        /** The engine the keyboard's own settings ask for; Auto keeps the on-device chain. Nano is never offered. */
        choice: ModelChoice = ModelChoice.Auto,
        /** Off by default: thinking spends the short rewrite cap on reasoning first (Chi 2026-12-19, Tone). */
        thinking: Boolean = false,
        /** Keyboard's own sampling options; null keeps the open chat's settings (useOpenChatSettings = true). */
        options: GenerationOptions? = null,
    ): RouteRequest = RouteRequest(
        history = listOf(ChatMsg(Role.SYSTEM, system), ChatMsg(Role.USER, user)),
        mode = RouteMode.LOCAL,
        private = true,
        toolsEnabled = false,
        choice = choice,
        ephemeral = true,
        maxTokens = maxTokens,
        thinking = thinking,
        options = options,
    )

    /** Words for the Debug panel `ime_run` record. Never text, never an app name. */
    fun logWords(privateMode: Boolean = false, maxTokens: Int? = null): String =
        "on-device" +
            (if (privateMode) "; private=on" else "") +
            (maxTokens?.let { "; maxTokens=$it" } ?: "")
}
