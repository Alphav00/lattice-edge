package dev.lattice.edge.ui

import dev.lattice.edge.screen.ScreenRedactor
import java.util.Locale

/** What the handoff inspector shows for one tile. Building it reads nothing from storage and writes nothing. */
internal data class PhiHandoffPreview(val payload: String, val shadow: String)

/**
 * The redacted user message a draft turn would send for this tile now (I7: never render raw
 * unredacted tile text in the handoff inspector), plus the tile's last shadow score in one line.
 */
internal fun phiHandoffPreview(
    tileId: String,
    title: String,
    sub: String,
    state: String,
    note: String,
    score: ShadowScore?,
    controllerAvailable: Boolean = true,
): PhiHandoffPreview {
    val shadow = when {
        !controllerAvailable -> "Draft controller unavailable. No shadow score for this tile."
        score == null -> "No shadow score for this tile."
        else -> listOfNotNull(
            "Last shadow score: ${score.status.name}",
            score.cosine?.let { "cosine " + String.format(Locale.US, "%.3f", it) },
            score.detail?.let { redactPreservingLines(it) },
            "${score.dim}d",
            "${score.latencyMs} ms",
        ).joinToString(" · ")
    }
    val user = PhiTileDraftPrompt.user(
        tileId = tileId,
        title = redactPreservingLines(title),
        sub = redactPreservingLines(sub),
        state = state,
        note = redactPreservingLines(note),
    )
    val payload = "SYSTEM:\n${PhiTileDraftPrompt.SYSTEM}\n\nUSER:\n$user"
    return PhiHandoffPreview(payload, shadow)
}

/** Runs the :core [ScreenRedactor] line by line so multiline tile notes keep their line breaks. */
private fun redactPreservingLines(text: String): String =
    text.lines().joinToString("\n") { line ->
        ScreenRedactor.redactLine(line, maxChars = maxOf(line.length, ScreenRedactor.NODE_MAX_CHARS))
    }
