package dev.lattice.edge.memory

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.text.Normalizer

/**
 * What a reaction does besides being recorded. Every effect runs ([available] true since phase 2):
 * [PIN] copies the reply into the scratch pad, [EXPLAIN] asks the model to explain its last answer,
 * [PROPOSE_MEMORY] opens the Memory editor prefilled from the reply (nothing is saved until Chi does).
 * [available] stays so a later effect can ship stored but switched off.
 */
enum class ReactionEffect(val wire: String, val label: String, val available: Boolean) {
    SIGNAL("signal", "Signal only", true),
    RETRY("retry", "Retry", true),
    PIN("pin", "Pin to scratch pad", true),
    EXPLAIN("explain", "Explain", true),
    PROPOSE_MEMORY("propose_memory", "Propose memory", true),
    ;

    companion object {
        /** Unknown or missing values read as [SIGNAL], so an entry from a later phase still shows. */
        fun fromWire(raw: String?): ReactionEffect = entries.firstOrNull { it.wire == raw } ?: SIGNAL
    }
}

/** Settings > Memory: how much the model is told about reactions. */
enum class ReactionContextMode(val label: String) {
    OFF("Off"),
    LEXICON("Lexicon"),
    LEXICON_AND_LAST("Lexicon + last"),
    ;

    companion object {
        val DEFAULT = LEXICON_AND_LAST

        fun fromStored(raw: String?): ReactionContextMode = entries.firstOrNull { it.name == raw } ?: DEFAULT
    }
}

/** One lexicon entry: a Memory Store record in [EmojiLexicon.NAMESPACE] whose key is the normalised emoji. */
data class LexiconEntry(
    val emoji: String,
    val meaning: String,
    val effect: ReactionEffect,
    /** How many times Chi was asked before the meaning was saved (provenance for later proposals). */
    val asked: Int,
    val record: MemoryRecord,
) {
    val localOnly: Boolean get() = record.tags.any { MemoryContext.normTag(it) == MemoryContext.TAG_LOCAL_ONLY }
}

/**
 * Emoji keys. A key is NFC with every variation selector (U+FE0F, U+FE0E) removed, so "❤️" and
 * "❤" are one entry. Skin-tone modifiers (U+1F3FB..U+1F3FF) are kept: "👍🏽" is its own entry,
 * because Chi may mean something different by it and merging is easy to add later, splitting is not.
 */
object EmojiKey {
    private const val VS15 = '\uFE0E'
    private const val VS16 = '\uFE0F'
    private const val KEYCAP = 0x20E3
    private const val MAX_CODE_POINTS = 16

    fun normalize(raw: String): String =
        Normalizer.normalize(raw.trim(), Normalizer.Form.NFC).filter { it != VS15 && it != VS16 }

    private const val ZWJ = 0x200D

    /**
     * Wide (non-BMP) emoji whose default presentation is text, so they need U+FE0F inside a sequence
     * (the white flag in the rainbow flag, the eye in the eye-in-speech-bubble, and a few people).
     */
    private val TEXT_DEFAULT_WIDE = setOf(0x1F3F3, 0x1F441, 0x1F5E8, 0x1F575, 0x1F3CC, 0x1F3CB, 0x1F574, 0x1F5E3)

    /**
     * [key] for display, with U+FE0F put back where the stored key dropped it, so it draws as an emoji,
     * not as text or as split glyphs: after a lone code point; after the base of a keycap ("1⃣" shows
     * as "1️⃣"); and after a text-default symbol that ends a key or comes before a ZWJ ("❤‍🔥" shows as
     * "❤️‍🔥", "🏳‍🌈" as "🏳️‍🌈"); and after every [NON_SO_TEXT_DEFAULT] code point ("‼‼" shows as
     * "‼️‼️"), which [looksLikeEmoji] accepts only with U+FE0F, so display(key) of every accepted
     * reaction passes it again. A code point followed by a skin-tone modifier is left alone.
     */
    fun display(key: String): String {
        if (key.isEmpty()) return key
        val cps = key.codePoints().toArray()
        if (cps.size == 1) return key + VS16
        val sb = StringBuilder(key.length + 4)
        for (i in cps.indices) {
            val cp = cps[i]
            sb.appendCodePoint(cp)
            val next = cps.getOrNull(i + 1)
            val needs = when {
                cp in NON_SO_TEXT_DEFAULT -> true
                next == KEYCAP -> cp in '0'.code..'9'.code || cp == '#'.code || cp == '*'.code
                next == null || next == ZWJ -> isTextDefaultSymbol(cp)
                else -> false
            }
            if (needs) sb.append(VS16)
        }
        return sb.toString()
    }

    /** A BMP symbol (most of them default to text, and an extra U+FE0F on the others is harmless), or one of [TEXT_DEFAULT_WIDE]. */
    private fun isTextDefaultSymbol(cp: Int): Boolean =
        (cp < 0x10000 && Character.getType(cp) == Character.OTHER_SYMBOL.toInt()) || cp in TEXT_DEFAULT_WIDE

    /**
     * Emoji (Unicode Emoji=Yes) that are not symbols (So) but punctuation, math symbols or, for "ℹ",
     * a letter. All default to text, so they are an emoji only when U+FE0F follows ("‼️", "ℹ️").
     */
    private val NON_SO_TEXT_DEFAULT = setOf(0x203C, 0x2049, 0x2139, 0x2194, 0x25FB, 0x25FC, 0x2934, 0x2935, 0x3030, 0x303D)

    /** Emoji that are not symbols (So) but default to emoji presentation, so they need no U+FE0F ("◽", "◾"). */
    private val NON_SO_EMOJI_DEFAULT = setOf(0x25FD, 0x25FE)

    /**
     * True when [raw] can be a reaction: at most [MAX_CODE_POINTS] code points, no letters or spaces,
     * and at least one symbol (So), regional indicator, keycap or other emoji (a [NON_SO_TEXT_DEFAULT]
     * code point only with U+FE0F after it). Plain text is refused.
     */
    fun looksLikeEmoji(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty()) return false
        val cps = s.codePoints().toArray()
        if (cps.size > MAX_CODE_POINTS) return false
        val emojiAt = BooleanArray(cps.size) { i ->
            val cp = cps[i]
            Character.getType(cp) == Character.OTHER_SYMBOL.toInt() || cp in 0x1F1E6..0x1F1FF || cp == KEYCAP ||
                cp in NON_SO_EMOJI_DEFAULT || (cp in NON_SO_TEXT_DEFAULT && cps.getOrNull(i + 1) == VS16.code)
        }
        if (cps.indices.any { i -> !emojiAt[i] && (Character.isLetter(cps[i]) || Character.isWhitespace(cps[i])) }) return false
        return emojiAt.any { it }
    }
}

/** The emoji lexicon: Memory Store records, value {"meaning", "effect", "asked"}. Pure helpers only. */
object EmojiLexicon {
    const val NAMESPACE = "lexicon.emoji"

    /** source_ref of the five seeded defaults (explicit_user_input: written when Chi first opens the react row). */
    const val SOURCE_REF_DEFAULT = "lexicon_default"

    /** source_ref of a meaning Chi typed or picked in the first-use sheet or the lexicon screen. */
    const val SOURCE_REF_USER = "lexicon_sheet"

    /** A skipped emoji is asked about at most this many times. */
    const val MAX_ASKS = 3

    const val MEANING_MAX_CHARS = 120

    data class Default(val emoji: String, val meaning: String, val effect: ReactionEffect)

    val DEFAULTS: List<Default> = listOf(
        Default("\uD83D\uDC4D", "good answer", ReactionEffect.SIGNAL), // thumbs up
        Default("\uD83D\uDC4E", "bad answer", ReactionEffect.SIGNAL), // thumbs down
        Default("\uD83D\uDD01", "try again", ReactionEffect.RETRY), // repeat
        Default("\uD83D\uDCCC", "pin this", ReactionEffect.PIN), // pushpin
        Default("\u2753", "explain this", ReactionEffect.EXPLAIN), // question mark
    )

    val DEFAULT_EMOJIS: List<String> = DEFAULTS.map { it.emoji }

    fun value(meaning: String, effect: ReactionEffect, asked: Int): JsonObject = buildJsonObject {
        put("meaning", meaning.trim().take(MEANING_MAX_CHARS))
        put("effect", effect.wire)
        put("asked", asked.coerceAtLeast(0))
    }

    /** The entry [r] holds, or null when it is not a lexicon record or its value has no meaning string. */
    fun entryOf(r: MemoryRecord): LexiconEntry? {
        if (r.namespace != NAMESPACE) return null
        val obj = r.value as? JsonObject ?: return null
        val meaning = (obj["meaning"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: return null
        val effect = ReactionEffect.fromWire((obj["effect"] as? JsonPrimitive)?.contentOrNull)
        val asked = (obj["asked"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: 0
        return LexiconEntry(EmojiKey.normalize(r.key), meaning, effect, asked, r)
    }

    /** First use: ask when there is no entry and Chi has skipped fewer than [MAX_ASKS] times. */
    fun shouldAsk(hasEntry: Boolean, asks: Int): Boolean = !hasEntry && asks < MAX_ASKS

    /** Three static suggested meanings for [key] (normalised); no model call in phase 1. */
    fun suggestions(key: String): List<String> = SUGGESTIONS[EmojiKey.normalize(key)] ?: GENERIC

    private val GENERIC = listOf("good", "not quite", "more like this")

    private val SUGGESTIONS: Map<String, List<String>> = mapOf(
        "\uD83D\uDC4D" to listOf("good answer", "yes, do that", "thanks"),
        "\uD83D\uDC4E" to listOf("bad answer", "wrong", "not what I asked"),
        "\uD83D\uDD01" to listOf("try again", "rephrase it", "another option"),
        "\uD83D\uDCCC" to listOf("pin this", "keep this for later", "important"),
        "\u2753" to listOf("explain this", "I don't follow", "why?"),
        "\u2764" to listOf("love it", "thank you", "perfect"),
        "\uD83D\uDE02" to listOf("funny", "made me laugh", "ridiculous"),
        "\uD83D\uDD25" to listOf("great", "more like this", "exciting"),
        "\uD83E\uDD14" to listOf("not sure", "think again", "interesting"),
        "\uD83D\uDC40" to listOf("look closer", "interesting", "noted"),
        "\uD83C\uDF89" to listOf("done", "great news", "celebrate"),
        "\uD83D\uDE4F" to listOf("thank you", "please", "hoping so"),
        "\uD83D\uDCAF" to listOf("exactly right", "fully agree", "perfect"),
    )
}
