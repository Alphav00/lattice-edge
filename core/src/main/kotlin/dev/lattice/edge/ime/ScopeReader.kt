package dev.lattice.edge.ime

import java.text.BreakIterator
import java.util.Locale

/** Scope rule (spec 3.0): selection, else current sentence. Partial reads refuse (F1/F2). */
object ScopeReader {
    sealed interface Result {
        data class Ok(val range: SourceRange) : Result
        data class Refused(val reason: String) : Result
    }

    /**
     * [before]/[after] are reads around the cursor of up to [requested] chars each; null = failed read.
     * [selStart]/[selEnd] are absolute offsets (-1 = unknown).
     */
    fun resolve(
        selected: String?, before: String?, after: String?, requested: Int,
        selStart: Int, selEnd: Int, editor: EditorIdentity,
    ): Result {
        if (selStart < 0 || selEnd < 0) return Result.Refused("Can't locate text in this field")
        if (selStart != selEnd) {
            if (selected == null || selected.length != selEnd - selStart) return Result.Refused("Can't read this field")
            return Result.Ok(SourceRange(selStart, selEnd, selected, editor))
        }
        if (before == null || after == null) return Result.Refused("Can't read this field")
        val text = before + after
        val cursor = before.length
        val it = BreakIterator.getSentenceInstance(Locale.ROOT).apply { setText(text) }
        // Sentence containing the cursor (cursor at a boundary belongs to the preceding sentence).
        val probe = if (cursor > 0) cursor - 1 else 0
        val startB = if (text.isEmpty()) 0 else it.preceding(probe + 1).let { s -> if (s == BreakIterator.DONE) 0 else s }
        val endB = if (text.isEmpty()) 0 else it.following(probe).let { e -> if (e == BreakIterator.DONE) text.length else e }
        // A boundary must be proven inside the read, or the read must reach the field edge:
        // start edge = the whole prefix was returned; end edge = nothing after the cursor.
        val reachedStart = startB > 0 || before.length == selStart
        val reachedEnd = endB < text.length || after.isEmpty() || text.substring(startB, endB).trimEnd().lastOrNull() in setOf('.', '!', '?')
        if (!reachedStart || !reachedEnd) return Result.Refused("Can't read the full sentence")
        val raw = text.substring(startB, endB)
        val sentence = raw.trimEnd()
        if (sentence.isBlank()) return Result.Refused("Nothing to refine")
        val absStart = selStart - cursor + startB
        return Result.Ok(SourceRange(absStart, absStart + sentence.length, sentence, editor))
    }
}
