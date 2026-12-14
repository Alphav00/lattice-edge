package dev.lattice.edge.ui

import dev.lattice.edge.data.DEFAULT_FALLBACK_WAIT_S
import dev.lattice.edge.decision.MediaPipeDecisionEngine
import dev.lattice.edge.engine.LlamaCppJniBackend
import dev.lattice.edge.hex.ConstantCheck
import dev.lattice.edge.hex.ConstantKind
import dev.lattice.edge.hex.SystemConstant
import dev.lattice.edge.hex.SystemConstants

/** The system constants that live in the app module, each read from its owner. [fallbackWaitSeconds] is the saved setting, when known. */
internal fun appSystemConstants(fallbackWaitSeconds: Int? = null): List<SystemConstant> = listOf(
    SystemConstant("decision.input_window", "Decision input window", MediaPipeDecisionEngine.MAX_TOKENS.toLong(), "tokens", ConstantKind.FIXED),
    SystemConstant("gguf.reply_default", "GGUF reply default", LlamaCppJniBackend.MAX_NEW_TOKENS.toLong(), "tokens", ConstantKind.DEFAULT),
    SystemConstant("owui.min_context", "Open WebUI context to set", OWUI_MIN_CONTEXT.toLong(), "tokens", ConstantKind.FIXED),
    SystemConstant("fallback.wait", "Fallback wait", DEFAULT_FALLBACK_WAIT_S.toLong(), "s", ConstantKind.DEFAULT, current = fallbackWaitSeconds?.toLong()),
)

/** Every system constant, core then app, against the Hex baseline: the rows of the Status panel. */
internal fun systemConstantChecks(fallbackWaitSeconds: Int? = null, bubbleDp: Int? = null, companionSounds: Boolean? = null): List<ConstantCheck> =
    SystemConstants.check(SystemConstants.core(bubbleDp, companionSounds) + appSystemConstants(fallbackWaitSeconds))
