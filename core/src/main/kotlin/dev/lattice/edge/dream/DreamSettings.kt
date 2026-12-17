package dev.lattice.edge.dream

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Settings > Learning > Dreaming. */
enum class DreamMode { OFF, NIGHTLY, MANUAL }

/** Settings > Learning > Dream engine. */
enum class DreamEngineChoice { ON_DEVICE, OPEN_WEBUI }

/**
 * Settings > Learning, stored as one JSON string. [decode] never throws and [clamped] keeps every
 * number in its range, so a bad stored value can only fall back to a default.
 */
@Serializable
data class DreamSettings(
    val mode: DreamMode = DreamMode.OFF,
    val requireCharging: Boolean = true,
    val requireIdle: Boolean = true,
    val engine: DreamEngineChoice = DreamEngineChoice.ON_DEVICE,
    /** "Allow dreaming on Open WebUI": off by default; without it an Open WebUI pick never runs. */
    val allowOpenWebUi: Boolean = false,
    val maxProposals: Int = DEFAULT_MAX_PROPOSALS,
    val maxPasses: Int = DEFAULT_MAX_PASSES,
    val maxMinutes: Int = DEFAULT_MAX_MINUTES,
    /** Blank means [DEFAULT_PROMPT]. */
    val prompt: String = "",
    val journalDays: Int = DEFAULT_JOURNAL_DAYS,
    /** When Dreaming was last set to NIGHTLY (millis), for the missed-run counter; 0 when never. */
    val nightlySince: Long = 0L,
    /**
     * "Learn while chatting": after each chat turn the background model proposes memory facts (on the phone
     * only). Proposals wait for Chi's tap; this switch only stops them being made.
     */
    val learnWhileChatting: Boolean = true,
) {
    fun clamped(): DreamSettings = copy(
        maxProposals = maxProposals.coerceIn(1, 50),
        maxPasses = maxPasses.coerceIn(1, 20),
        maxMinutes = maxMinutes.coerceIn(1, 60),
        journalDays = journalDays.coerceIn(MIN_JOURNAL_DAYS, MAX_JOURNAL_DAYS),
        prompt = prompt.take(MAX_PROMPT_CHARS),
    )

    val effectivePrompt: String get() = prompt.trim().ifEmpty { DEFAULT_PROMPT }

    fun encode(): String = json.encodeToString(serializer(), clamped())

    companion object {
        const val DEFAULT_MAX_PROPOSALS = 10
        const val DEFAULT_MAX_PASSES = 5
        const val DEFAULT_MAX_MINUTES = 10
        const val DEFAULT_JOURNAL_DAYS = 30
        const val MIN_JOURNAL_DAYS = 7
        const val MAX_JOURNAL_DAYS = 90
        const val MAX_PROMPT_CHARS = 2_000

        /** The instructions at the top of every pass. The line grammar is ProposalLineParser's. */
        val DEFAULT_PROMPT: String = """
            You tidy a personal assistant's memory. Answer only with lines in this format, one per line, nothing else:
            EMOJI|<emoji>|<what the emoji means to the user, at most 80 characters>
            MERGE|<id>,<id>|<one note that says what both notes say, at most 500 characters>
            DROP|<id>|<why this note is not needed, at most 120 characters>
            NONE
            Use only the emoji and note ids listed below. Write NONE when nothing fits.
        """.trimIndent()

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun decode(raw: String?): DreamSettings {
            if (raw.isNullOrBlank()) return DreamSettings()
            return try {
                json.decodeFromString(serializer(), raw).clamped()
            } catch (e: Exception) {
                DreamSettings()
            }
        }
    }
}

/** Nightly timing and the missed-run counter, pure so they are tested off the phone. */
object DreamSchedule {
    const val DAY_MILLIS: Long = 24L * 60 * 60 * 1000
    const val NIGHT_HOUR = 3
    const val MISSED_NIGHTS_PROMPT = 3

    /**
     * Whole nights since the later of [nightlySince] and [lastCompletedAt] without a completed run.
     * 0 when nightly was never on.
     */
    fun missedNights(nightlySince: Long, lastCompletedAt: Long?, now: Long): Int {
        if (nightlySince <= 0L) return 0
        val from = maxOf(nightlySince, lastCompletedAt ?: 0L)
        if (now <= from) return 0
        return ((now - from) / DAY_MILLIS).toInt()
    }

    /** Whether Settings shows "Dream now" for missed nights: nightly is on and three nights passed without a run. */
    fun showDreamNow(s: DreamSettings, lastCompletedAt: Long?, now: Long): Boolean =
        s.mode == DreamMode.NIGHTLY && missedNights(s.nightlySince, lastCompletedAt, now) >= MISSED_NIGHTS_PROMPT

    /** Millis from [now] to the next [NIGHT_HOUR]:00 in the zone of [offsetMillis] (UTC offset at [now]). */
    fun delayToNight(now: Long, offsetMillis: Long): Long {
        val local = now + offsetMillis
        val dayStart = Math.floorDiv(local, DAY_MILLIS) * DAY_MILLIS
        var target = dayStart + NIGHT_HOUR * 60L * 60 * 1000
        if (target <= local) target += DAY_MILLIS
        return target - local
    }
}
