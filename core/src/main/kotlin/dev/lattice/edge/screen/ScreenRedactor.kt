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

    private val WHITESPACE = Regex("\\s+")
    /** 13 or more digits, grouped by single spaces or dashes: a card or account number; longer runs are masked too so a cut can't expose them; the quantifiers are possessive so a very long run can't overflow the stack. */
    private val CARD = Regex("(?<!\\d)\\d(?:[ -]?+\\d){12,}+(?!\\d)")
    private val SSN = Regex("(?<!\\d)\\d{3}-\\d{2}-\\d{4}(?!\\d)")
    private val CODE_WORDS = Regex("(?i)\\b(code|otp|pin|passcode|passcodes|verification|one-time|security|2fa|token)\\b")
    /** 4+4, 4 to 8 digits, or 3+3, in a code-word node: a one-time code; `. , : / -` is a number edge only with a digit beyond it. */
    private val DIGIT_RUN = Regex("(?<!\\d)(?<!\\d[.,:/-])(?:\\d{4}[ -]\\d{4}|\\d{4,8}|\\d{3}[ -]\\d{3})(?![\\d%]|[.,:/-]\\d|\\s?(?:am|pm|usd|eur|gbp)\\b)")
    /** A node that is only 4 to 8 digits, with at most one space or dash inside: a code shown alone. */
    private val CODE_ONLY = Regex("\\d{2,4}[ -]?\\d{2,4}")

    fun redact(
        snapshot: ScreenSnapshot,
        neverAi: Set<String>,
        ownPackage: String,
        denyList: Set<String> = ScreenDenyList.DEFAULT,
    ): ScreenRedaction {
        val host = snapshot.hostPackage?.trim()
        val sensitive = snapshot.focusedField?.let { f ->
            f.password || SensitivityGate.classify(f.inputType, f.imeOptions, true, host, neverAi) == Sensitivity.SENSITIVE
        } ?: false
        refusal(host, neverAi, ownPackage, denyList, sensitive).let { if (it != null) return ScreenRedaction.Refused(it) }

        var dropped = 0
        var masked = 0
        val seen = HashSet<String>()
        val kept = ArrayList<ScreenNode>()
        for (n in snapshot.nodes) {
            val ruleDrop = !dev.lattice.edge.router.PrivacyFilter.SCREEN_RULES_OFF && (n.password || n.sensitive)
            if (ruleDrop || (n.editable && n.focused)) { dropped++; continue }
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
            // Mask runs before the cut, so a cut can't shorten a number below the card rule's 13 digits.
            windowTitle = snapshot.windowTitle?.let { label(mask(it.replace(WHITESPACE, " ").trim())) }?.takeIf { it.isNotEmpty() },
            nodes = kept,
        )
        return ScreenRedaction.Ok(out, dropped, masked)
    }

    /**
     * The one refusal rule for screen text and the keyboard field ([dev.lattice.edge.screen.FieldTurn]): the
     * host must be known, must not be this app, must not be on the never-AI list or the deny list, and the
     * focused field must not be sensitive. Null means the text may be used.
     */
    fun refusal(
        hostPackage: String?,
        neverAi: Set<String>,
        ownPackage: String,
        denyList: Set<String>,
        sensitiveField: Boolean = false,
    ): ScreenRefusal? {
        val host = hostPackage?.trim()
        if (host.isNullOrEmpty()) return ScreenRefusal.NO_HOST
        if (host == ownPackage) return ScreenRefusal.OWN_APP
        // crunch-v9 (Chi 12:06Z 12-19): never-AI and the bank/health deny list hold whatever the debug switches say.
        if (host in neverAi) return ScreenRefusal.NEVER_AI
        if (ScreenDenyList.matches(denyList, host)) return ScreenRefusal.DENY_LIST
        if (dev.lattice.edge.router.PrivacyFilter.SCREEN_RULES_OFF) return null
        if (sensitiveField) return ScreenRefusal.SENSITIVE_FIELD
        return null
    }

    /** [text] with card numbers, SSN-shaped IDs and one-time codes replaced. */
    internal fun mask(text: String): String {
        if (dev.lattice.edge.router.PrivacyFilter.SCREEN_RULES_OFF) return text
        var t = CARD.replace(text, MASK_CARD)
        t = SSN.replace(t, MASK_ID)
        if (CODE_ONLY.matches(t.trim()) && t.trim().count { it.isDigit() } in 4..8) return MASK_CODE
        if (CODE_WORDS.containsMatchIn(t)) t = DIGIT_RUN.replace(t, MASK_CODE)
        return t
    }

    /**
     * One redacted log line for the debug stream: whitespace collapsed, card, ID and code-like
     * digit runs masked with [mask], then cut to [maxChars].
     */
    fun redactLine(text: String, maxChars: Int = NODE_MAX_CHARS): String =
        MemoryContext.cut(mask(text.replace(WHITESPACE, " ").trim()), maxChars)

    private fun label(s: String): String = MemoryContext.cut(s.replace(WHITESPACE, " ").trim(), LABEL_MAX_CHARS)
}
