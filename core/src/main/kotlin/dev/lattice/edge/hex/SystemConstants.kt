package dev.lattice.edge.hex

import dev.lattice.edge.avatar.EdgeDock
import dev.lattice.edge.avatar.FrameClock
import dev.lattice.edge.avatar.CompanionSounds
import dev.lattice.edge.avatar.Roam
import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.decision.DecisionArgs
import dev.lattice.edge.dream.DreamSettings
import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.engine.GemmaWindow
import dev.lattice.edge.engine.NanoPolicy
import dev.lattice.edge.ime.ScopeReader

/** FIXED: a cap in the code that no setting changes. DEFAULT: the value a setting starts at. */
enum class ConstantKind { FIXED, DEFAULT }

/**
 * One system constant: [value] is read from the place the code really uses, never typed again here.
 * [current] is the user's saved value for a [ConstantKind.DEFAULT] constant, when the caller knows it.
 */
data class SystemConstant(
    val id: String,
    val label: String,
    val value: Long,
    val unit: String,
    val kind: ConstantKind,
    val current: Long? = null,
)

/** MATCH: equals the baseline. CUSTOM: the default matches, the user chose another value. DRIFT: the code left the baseline. UNLISTED: the baseline does not know this id. */
enum class ConstantStatus { MATCH, CUSTOM, DRIFT, UNLISTED }

/** A constant set against the baseline, with the two lines the Status screen shows. */
data class ConstantCheck(val constant: SystemConstant, val baseline: Long?, val status: ConstantStatus) {
    /** The value in force on this phone: the user's value when there is one, otherwise the code's. */
    val valueText: String get() = HexBaseline.format(constant.current ?: constant.value, constant.unit)

    val stateText: String get() = when (status) {
        ConstantStatus.MATCH -> "Matches the baseline"
        ConstantStatus.CUSTOM -> "Your setting. The default is ${HexBaseline.format(constant.value, constant.unit)}"
        ConstantStatus.DRIFT -> "Differs from the baseline of ${HexBaseline.format(baseline ?: 0, constant.unit)}"
        ConstantStatus.UNLISTED -> "Not in the baseline"
    }
}

/**
 * The Hex baseline of record: the one place where the audited numbers are written a second time, on
 * purpose. [SystemConstants] reads the live values from the code; a test fails when the two differ, so
 * changing a cap means changing this table in the same pull request, where a reviewer sees it.
 * History and the reason for each value: docs/HEX_CONSTANTS.md.
 */
object HexBaseline {
    val VALUES: Map<String, Long> = mapOf(
        "keyboard.rewrite_cap" to 8_000L,
        "litert.window_full" to 8_192L,
        "litert.window_reduced" to 4_096L,
        "nano.prompt_cap" to 4_000L,
        "context.reply_reserve" to 1_024L,
        "decision.situation_cap" to 4_000L,
        "decision.input_window" to 512L,
        "gguf.reply_default" to 4_096L,
        "owui.min_context" to 32_000L,
        "fallback.wait" to 20L,
        "dream.proposals" to 10L,
        "dream.passes" to 5L,
        "dream.minutes" to 10L,
        "dream.journal_days" to 30L,
        "overlay.tick" to 33L,
        "roam.tick" to 33L,
        "overlay.bubble" to 60L,
        "overlay.bubble_min" to 48L,
        "overlay.bubble_max" to 120L,
        "overlay.sounds" to 0L,
        "debug.log_capacity" to 100L,
    )

    /** Ids whose live value lives in the app module; the app passes them to [SystemConstants.check]. */
    val APP_IDS: Set<String> = setOf("decision.input_window", "gguf.reply_default", "owui.min_context", "fallback.wait")

    /** "8,000 characters", "33 ms": digits grouped with a comma whatever the phone's locale, then the unit. */
    fun format(value: Long, unit: String): String {
        val digits = kotlin.math.abs(value).toString().reversed().chunked(3).joinToString(",").reversed()
        return (if (value < 0) "-" else "") + digits + " " + unit
    }
}

object SystemConstants {
    /** The constants that live in this module, each read from its owner. */
    fun core(bubbleDp: Int? = null, companionSounds: Boolean? = null): List<SystemConstant> = listOf(
        SystemConstant("keyboard.rewrite_cap", "Keyboard rewrite cap", ScopeReader.WHOLE_MAX.toLong(), "characters", ConstantKind.FIXED),
        SystemConstant("litert.window_full", "LiteRT-LM window", GemmaWindow.FULL.toLong(), "tokens", ConstantKind.FIXED),
        SystemConstant("litert.window_reduced", "LiteRT-LM window after a failed load", GemmaWindow.REDUCED.toLong(), "tokens", ConstantKind.FIXED),
        SystemConstant("nano.prompt_cap", "Gemini Nano prompt cap", NanoPolicy.MAX_PROMPT_CHARS.toLong(), "characters", ConstantKind.FIXED),
        SystemConstant("context.reply_reserve", "Room kept for the reply", ContextBudget.DEFAULT_RESERVE.toLong(), "tokens", ConstantKind.FIXED),
        SystemConstant("decision.situation_cap", "Decision situation cap", DecisionArgs.MAX_SITUATION_CHARS.toLong(), "characters", ConstantKind.FIXED),
        SystemConstant("dream.proposals", "Dreaming proposals a run", DreamSettings.DEFAULT_MAX_PROPOSALS.toLong(), "proposals", ConstantKind.DEFAULT),
        SystemConstant("dream.passes", "Dreaming passes a run", DreamSettings.DEFAULT_MAX_PASSES.toLong(), "passes", ConstantKind.DEFAULT),
        SystemConstant("dream.minutes", "Dreaming time a run", DreamSettings.DEFAULT_MAX_MINUTES.toLong(), "min", ConstantKind.DEFAULT),
        SystemConstant("dream.journal_days", "Dream journal kept", DreamSettings.DEFAULT_JOURNAL_DAYS.toLong(), "days", ConstantKind.DEFAULT),
        SystemConstant("overlay.tick", "Companion frame tick", FrameClock.CONTINUOUS_MS, "ms", ConstantKind.FIXED),
        SystemConstant("roam.tick", "Companion roam tick", Roam.TICK_MS, "ms", ConstantKind.FIXED),
        SystemConstant("overlay.bubble", "Companion bubble size", EdgeDock.BUBBLE_DP.toLong(), "dp", ConstantKind.DEFAULT, current = bubbleDp?.toLong()),
        SystemConstant("overlay.bubble_min", "Smallest bubble", EdgeDock.MIN_BUBBLE_DP.toLong(), "dp", ConstantKind.FIXED),
        SystemConstant("overlay.bubble_max", "Largest bubble", EdgeDock.MAX_BUBBLE_DP.toLong(), "dp", ConstantKind.FIXED),
        SystemConstant("overlay.sounds", "Companion sounds", if (CompanionSounds.DEFAULT_ENABLED) 1L else 0L, "flag (0 off, 1 on)", ConstantKind.DEFAULT, current = companionSounds?.let { if (it) 1L else 0L }),
        SystemConstant("debug.log_capacity", "Debug events kept", DebugLog.DEFAULT_CAPACITY.toLong(), "events", ConstantKind.FIXED),
    )

    /**
     * Each constant against [baseline], in the order given. The code's own value decides MATCH or DRIFT;
     * a user value that differs from a matching default is CUSTOM, never a fault.
     */
    fun check(constants: List<SystemConstant>, baseline: Map<String, Long> = HexBaseline.VALUES): List<ConstantCheck> =
        constants.map { c ->
            val b = baseline[c.id]
            val status = when {
                b == null -> ConstantStatus.UNLISTED
                c.value != b -> ConstantStatus.DRIFT
                c.kind == ConstantKind.DEFAULT && c.current != null && c.current != c.value -> ConstantStatus.CUSTOM
                else -> ConstantStatus.MATCH
            }
            ConstantCheck(c, b, status)
        }

    /** True when no constant drifted and none is missing from the baseline. */
    fun holds(checks: List<ConstantCheck>): Boolean =
        checks.none { it.status == ConstantStatus.DRIFT || it.status == ConstantStatus.UNLISTED }

    /** "20 constants, all match the baseline" or "20 constants, 2 differ from the baseline". */
    fun summary(checks: List<ConstantCheck>): String {
        val bad = checks.count { it.status == ConstantStatus.DRIFT || it.status == ConstantStatus.UNLISTED }
        val n = "${checks.size} constant${if (checks.size == 1) "" else "s"}"
        return if (bad == 0) "$n, all match the baseline" else "$n, $bad differ${if (bad == 1) "s" else ""} from the baseline"
    }
}
