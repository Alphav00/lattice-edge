package dev.lattice.edge.memory

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.text.Normalizer

/**
 * What a reaction does besides being recorded. Phase 1 runs [SIGNAL] and [RETRY]; the others are
 * stored and shown, but marked "coming soon" and do nothing yet ([available] false).
 */
enum class ReactionEffect(val wire: String, val label: String, val available: Boolean) {
    SIGNAL("signal", "Signal only", true),
    RETRY("retry", "Retry", true),
    PIN("pin", "Pin to scratch pad", false),
    EXPLAIN("explain", "Explain", false),
    PROPOSE_MEMORY("propose_memory", "Propose memory", false),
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

    /** [key] for display: a lone code point gets U+FE0F back so it draws as an emoji, not as text. */
    fun display(key: String): String = if (key.isNotEmpty() && key.codePointCount(0, key.length) == 1) key + VS16 else key

    /**
     * True when [raw] can be a reaction: at most [MAX_CODE_POINTS] code points, no letters or spaces,
     * and at least one symbol (So), regional indicator or keycap. Plain text is refused.
     */
    fun looksLikeEmoji(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty()) return false
        val cps = s.codePoints().toArray()
        if (cps.size > MAX_CODE_POINTS) return false
        if (cps.any { Character.isLetter(it) || Character.isWhitespace(it) }) return false
        return cps.any { cp ->
            Character.getType(cp) == Character.OTHER_SYMBOL.toInt() || cp in 0x1F1E6..0x1F1FF || cp == KEYCAP
        }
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
