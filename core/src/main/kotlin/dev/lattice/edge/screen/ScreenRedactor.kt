package dev.lattice.edge.screen

import dev.lattice.edge.ime.Sensitivity
import dev.lattice.edge.ime.SensitivityGate
import dev.lattice.edge.memory.MemoryContext

/** Why a whole snapshot was refused. [logWord] holds words only: never text, never an app name. */
enum class ScreenRefusal(val logWord: String) {
    NO_HOST("unknown app"),
    OWN_APP("own app"),
    NEVER_AI("never-AI app"),
    DENY_LIST("deny-listed app"),
    SENSITIVE_FIELD("sensitive field"),
}

sealed interface ScreenRedaction {
    data class Ok(val snapshot: ScreenSnapshot, val dropped: Int, val masked: Int) : ScreenRedaction
    data class Refused(val reason: ScreenRefusal) : ScreenRedaction
}

/**
 * Fail-closed redaction of a [ScreenSnapshot] (pure, deterministic: the same input gives byte-identical output).
 *
 * Refuses the whole snapshot when the host package is unknown, is this app, is on the never-AI list or the
 * [ScreenDenyList], or when the focused field is a password or a Gate 0 SENSITIVE field.
 * Otherwise it drops password nodes, nodes the app marked sensitive and the focused editable field
 * (that text belongs to the keyboard's own flow), masks card, ID and one-time-code digit runs, collapses
 * whitespace, cuts each line to [NODE_MAX_CHARS] and removes empty lines and repeats, keeping order.
 */
object ScreenRedactor {
    const val NODE_MAX_CHARS = 300
    const val LABEL_MAX_CHARS = 80
    const val MASK_CARD = "[number]"
    const val MASK_CODE = "[code]"
    const val MASK_ID = "[id]"
    const val MASK_EMAIL = "[email]"
    const val MASK_PHONE = "[phone]"

    private val WHITESPACE = Regex("\\s+")
    /** 13 to 19 digits, grouped by single spaces or dashes: a card or account number. */
    private val CARD = Regex("(?<!\\d)\\d(?:[ -]?\\d){12,18}(?!\\d)")
    private val SSN = Regex("(?<!\\d)\\d{3}-\\d{2}-\\d{4}(?!\\d)")
    private val CODE_WORDS = Regex("(?i)\\b(code|otp|pin|passcode|passcodes|verification|one-time|security|2fa|token)\\b")
    private val DIGIT_RUN = Regex("(?<![\\d.,:/-])(?:\\d{4,8}|\\d{3}[ -]\\d{3})(?![\\d.,:/%-]|\\s?(?:am|pm|usd|eur|gbp)\\b)")
    /** A node that is only 4 to 8 digits, with at most one space or dash inside: a code shown alone. */
    private val CODE_ONLY = Regex("\\d{2,4}[ -]?\\d{2,4}")
    private val EMAIL = Regex("(?<![\\w.+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}(?![\\w])")
    /** An address the per-line cut ([NODE_MAX_CHARS], `…`) ended in the middle of. */
    private val EMAIL_CUT = Regex("(?<![\\w.+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]*…")
    /**
     * A run of digits with phone separators (ASCII and no-break space, hyphen and dash variants). A run of
     * 7 or more digits is masked unless it is one date; neighbouring numbers merged into one run are masked
     * together. Not followed by a word character or `:digit` (a clock time), so "2026-12-09 20:40" stays.
     */
    private val PHONE = Regex("(?<![\\w])\\+?\\(?\\d[\\d ().\\u00A0\\u2010\\u2011\\u2012\\u2013-]{5,}\\d(?![\\w]|:\\d)")
    private val DATE = Regex("\\d{1,4}([./-])\\d{1,2}\\1\\d{1,4}")

    fun redact(
        snapshot: ScreenSnapshot,
        neverAi: Set<String>,
        ownPackage: String,
        denyList: Set<String> = ScreenDenyList.DEFAULT,
    ): ScreenRedaction {
        val host = snapshot.hostPackage?.trim()
        if (host.isNullOrEmpty()) return ScreenRedaction.Refused(ScreenRefusal.NO_HOST)
        if (host == ownPackage) return ScreenRedaction.Refused(ScreenRefusal.OWN_APP)
        if (host in neverAi) return ScreenRedaction.Refused(ScreenRefusal.NEVER_AI)
        if (ScreenDenyList.matches(denyList, host)) return ScreenRedaction.Refused(ScreenRefusal.DENY_LIST)
        snapshot.focusedField?.let { f ->
            val sensitive = f.password || SensitivityGate.classify(f.inputType, f.imeOptions, true, host, neverAi) == Sensitivity.SENSITIVE
            if (sensitive) return ScreenRedaction.Refused(ScreenRefusal.SENSITIVE_FIELD)
        }

        var dropped = 0
        var masked = 0
        val seen = HashSet<String>()
        val kept = ArrayList<ScreenNode>()
        for (n in snapshot.nodes) {
            if (n.password || n.sensitive || (n.editable && n.focused)) { dropped++; continue }
            var text = n.text.replace(WHITESPACE, " ").trim()
            if (text.isEmpty()) continue
            val m = mask(text)
            if (m != text) masked++
            text = MemoryContext.cut(m, NODE_MAX_CHARS)
            if (!seen.add(text)) continue
            kept += n.copy(text = text)
        }
        val out = snapshot.copy(
            hostPackage = host,
            appLabel = snapshot.appLabel?.let { label(it) },
            windowTitle = snapshot.windowTitle?.let { mask(label(it)) }?.takeIf { it.isNotEmpty() },
            nodes = kept,
        )
        return ScreenRedaction.Ok(out, dropped, masked)
    }

    /** [text] with card numbers, SSN-shaped IDs and one-time codes replaced. */
    internal fun mask(text: String): String {
        var t = CARD.replace(text, MASK_CARD)
        t = SSN.replace(t, MASK_ID)
        if (CODE_ONLY.matches(t.trim()) && t.trim().count { it.isDigit() } in 4..8) return MASK_CODE
        if (CODE_WORDS.containsMatchIn(t)) t = DIGIT_RUN.replace(t, MASK_CODE)
        return t
    }

    /**
     * The extra masking for the copy that may go to Open WebUI (#123 cloud slice): email addresses and phone
     * numbers, which screen text often holds for other people. The on-device copy keeps them. Pure.
     * It errs towards masking: long order numbers, ZIP+4 codes and year ranges can become `[phone]` too.
     */
    fun maskForCloud(text: String): String {
        val t = EMAIL_CUT.replace(EMAIL.replace(text, MASK_EMAIL), "$MASK_EMAIL…")
        return PHONE.replace(t) { m ->
            val digits = m.value.count { it.isDigit() }
            if (digits >= 7 && !DATE.matches(m.value.trimStart('(', '+'))) MASK_PHONE else m.value
        }
    }

    private fun label(s: String): String = MemoryContext.cut(s.replace(WHITESPACE, " ").trim(), LABEL_MAX_CHARS)
}
