package dev.lattice.edge.ime

import java.text.BreakIterator
import java.util.Locale

/**
 * Scope rule (spec 3.0): selection, else the whole message ([whole], decided by Chi on #94), or the current
 * sentence when the user picks "Current Sentence" ([resolve] with sentenceOnly). Partial reads refuse (F1/F2).
 */
object ScopeReader {
    sealed interface Result {
        /**
         * [fieldChars] is the length of the whole field when the read proved both field edges, else null.
         * [wholeField] is true when nothing but blanks lies outside [range] (selections never claim it).
         */
        data class Ok(val range: SourceRange, val fieldChars: Int? = null, val wholeField: Boolean = false) : Result
        data class Refused(val reason: String) : Result
    }

    /**
     * [before]/[after] are reads around the cursor of up to [requested] chars each; null = failed read.
     * As InputConnection reads them, [before] ends at the selection start and [after] begins at the
     * selection end. [rawStart]/[rawEnd] are absolute selection offsets in either order (-1 = unknown).
     * [sentenceOnly] (Tone/Translate "Current Sentence"): the sentence(s) around the selection, not the selection.
     */
    fun resolve(
        selected: String?, before: String?, after: String?, requested: Int,
        rawStart: Int, rawEnd: Int, editor: EditorIdentity, sentenceOnly: Boolean = false,
    ): Result {
        // Android may report a selection backwards (anchor after focus); offsets are what matter.
        val selStart = minOf(rawStart, rawEnd)
        val selEnd = maxOf(rawStart, rawEnd)
        if (selStart < 0 || selEnd < 0) return Result.Refused("Can't locate text in this field")
        if (selStart != selEnd && (selected == null || selected.length != selEnd - selStart)) return Result.Refused("Can't read this field")
        // Same cap as a whole-message run (Chi, #94), in both scopes: a longer selection could overflow the
        // engines' window and come back cut short, then replace the whole selection.
        if (selStart != selEnd && selected!!.length > WHOLE_MAX) return Result.Refused(SELECTION_TOO_LONG)
        if (selStart != selEnd && !sentenceOnly) return Result.Ok(SourceRange(selStart, selEnd, selected!!, editor))
        if (before == null || after == null) return Result.Refused("Can't read this field")
        // More text before the selection than its start offset allows: the offset is stale (it lags the cursor).
        if (before.length > selStart) return Result.Refused("Can't locate text in this field")
        // The selected text sits between the two reads; without it the sentence would have a hole.
        val mid = if (selStart != selEnd) selected!! else ""
        val text = before + mid + after
        val cursor = before.length
        val it = BreakIterator.getSentenceInstance(Locale.ROOT).apply { setText(text) }
        // Sentence containing the cursor (cursor at a boundary belongs to the preceding sentence).
        // With a selection: from the sentence of its first char to the sentence of its last char.
        // Whitespace at either end of the selection belongs to no sentence, so probe from its first and last
        // non-blank chars; otherwise a selection starting with a space would pull in the previous sentence.
        val first = mid.indexOfFirst { c -> !c.isWhitespace() }
        val probe = when {
            first >= 0 -> cursor + first
            mid.isNotEmpty() -> cursor
            cursor > 0 -> cursor - 1
            else -> 0
        }
        val endProbe = when {
            first >= 0 -> cursor + mid.indexOfLast { c -> !c.isWhitespace() }
            mid.isNotEmpty() -> cursor + mid.length - 1
            else -> probe
        }
        val startB = if (text.isEmpty()) 0 else it.preceding(probe + 1).let { s -> if (s == BreakIterator.DONE) 0 else s }
        val endB = if (text.isEmpty()) 0 else it.following(endProbe).let { e -> if (e == BreakIterator.DONE) text.length else e }
        // A boundary must be proven inside the read, or the read must reach the field edge:
        // start edge = the whole prefix was returned; end edge = the after-read came back short.
        // Short means at least two under [requested], the margin [whole] keeps for a host that drops a char
        // to keep an emoji whole; a read cut at the cap can end mid-sentence ("version 3." of "version 3.5").
        val reachedStart = startB > 0 || before.length == selStart
        val reachedEnd = endB < text.length || after.isEmpty() || after.length < requested - 1
        if (!reachedStart || !reachedEnd) return Result.Refused("Can't read the full sentence")
        val raw = text.substring(startB, endB)
        val sentence = raw.trimEnd()
        if (sentence.isBlank()) return Result.Refused("Nothing to refine")
        // The sentence around a selection can outgrow the cap the selection itself met. Selecting less can't
        // help here (this scope always takes the whole sentence), so point at the Selection pill instead.
        if (sentence.length > WHOLE_MAX) return Result.Refused(SENTENCE_TOO_LONG)
        val absStart = selStart - cursor + startB
        // Field length is known only when the read reached both field edges (start: all of the prefix came back;
        // end: the after-read came back at least two short of the request, the same margin as above and [whole]).
        val knownField = if (before.length == selStart && after.length < requested - 1) text.length else null
        val whole = knownField != null && text.substring(0, startB).isBlank() && text.substring(startB + sentence.length).isBlank()
        return Result.Ok(SourceRange(absStart, absStart + sentence.length, sentence, editor), knownField, whole)
    }

    /**
     * No selection, AUTO scope: the whole field, trimmed of blank space at both ends. The read must prove both
     * field edges ([before] is the whole prefix, [after] came back short of [requested]); a field too long to
     * read whole, or longer than [maxChars], is refused rather than cut, so a run never rewrites part of a message by surprise.
     * A selection still wins; callers pass it to [resolve].
     */
    fun whole(
        before: String?, after: String?, requested: Int, rawStart: Int, rawEnd: Int, editor: EditorIdentity,
        maxChars: Int = WHOLE_MAX,
    ): Result {
        val selStart = minOf(rawStart, rawEnd)
        val selEnd = maxOf(rawStart, rawEnd)
        if (selStart < 0 || selEnd < 0) return Result.Refused("Can't locate text in this field")
        if (selStart != selEnd) return Result.Refused("Can't read this field")
        if (before == null || after == null) return Result.Refused("Can't read this field")
        if (before.length > selStart) return Result.Refused("Can't locate text in this field")
        // A short read before the cursor with room to spare means the offset is stale, not that the field is long.
        if (before.length < selStart && before.length < requested - 1) return Result.Refused("Can't locate text in this field")
        // Start edge: the whole prefix came back. End edge: the after-read stopped at least two short of the
        // request, so a host that drops one char to keep a surrogate pair whole can't pass a cut read as the end.
        if (before.length < selStart || after.length > requested - 2) return Result.Refused(TOO_LONG)
        val text = before + after
        // A total cap, so the limit doesn't depend on where the cursor sits and the run fits the engines' budgets.
        if (text.length > maxChars) return Result.Refused(TOO_LONG)
        val first = text.indexOfFirst { c -> !c.isWhitespace() }
        if (first < 0) return Result.Refused("Nothing to refine")
        val last = text.indexOfLast { c -> !c.isWhitespace() }
        val body = text.substring(first, last + 1)
        return Result.Ok(SourceRange(first, first + body.length, body, editor), text.length, wholeField = true)
    }

    /** Whole-message cap: about 2000 tokens in, leaving room for the reply in Gemma's 8192-token window. */
    const val WHOLE_MAX = 8000
    const val SELECTION_TOO_LONG = "Selection too long. Select up to 8000 characters"
    const val SENTENCE_TOO_LONG = "Sentence over 8000 characters. Use the Selection pill to rewrite part of it"
    const val TOO_LONG = "Message too long to rewrite whole. Select the part to rewrite"
}
