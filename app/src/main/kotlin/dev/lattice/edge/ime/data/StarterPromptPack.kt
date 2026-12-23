package dev.lattice.edge.ime.data

import android.content.Context
import android.util.Log
import dev.lattice.edge.hash.sha256

/** In-app display name for the built-in pack of action-ready prompts. */
const val STARTER_PACK_NAME = "Starter Pack"

/** Immutable definition of a preloaded prompt seeded into [ImeDatabase] once on first run. */
data class StarterPrompt(
    val id: String,
    val title: String,
    val body: String,
    val tags: String = "starter",
)

/**
 * Ten practical, action-oriented prompts preloaded so Lattice Edge works out of the box.
 * Uses only real wired on-device capabilities and tools (get_time, battery_status, set_timer,
 * open_url, remember, recall, decide, frame, fetch_url, and local rewrite/summarize/drafting).
 */
val STARTER_PROMPT_PACK: List<StarterPrompt> = listOf(
    StarterPrompt(
        id = "starter-01-morning-brief",
        title = "Morning Brief (Time & Battery)",
        body = "Check the current time with get_time and my battery with battery_status. Use recall to surface any notes I saved for today, then give me a tight 3-bullet morning snapshot.",
        tags = "starter,daily",
    ),
    StarterPrompt(
        id = "starter-02-focus-sprint",
        title = "25-Minute Focus Sprint",
        body = "Start a 25-minute focus timer using set_timer, then give me a one-sentence kickoff plan for the task I name next.",
        tags = "starter,focus",
    ),
    StarterPrompt(
        id = "starter-03-quick-capture",
        title = "Quick Capture to Memory",
        body = "Save the key fact, preference, or decision I paste below using remember, and confirm in one line what you stored.",
        tags = "starter,memory",
    ),
    StarterPrompt(
        id = "starter-04-recall-notes",
        title = "Recall My Notes",
        body = "Search my saved local memory using recall for the topic I mention next, and summarize the relevant items in short bullets.",
        tags = "starter,memory",
    ),
    StarterPrompt(
        id = "starter-05-summarize-link",
        title = "Summarize a Link",
        body = "Fetch the page URL I paste below using fetch_url, then return a 5-bullet summary covering the key facts, takeaways, and any open questions.",
        tags = "starter,summary",
    ),
    StarterPrompt(
        id = "starter-06-decision-frame",
        title = "Decision Frame (Pros & Cons)",
        body = "Use decide or frame to compare the options I paste below on speed, cost, risk, and reversibility, then recommend one clear next step.",
        tags = "starter,decide",
    ),
    StarterPrompt(
        id = "starter-07-tighten-draft",
        title = "Tighten & Polish Draft",
        body = "Rewrite the text I paste below so it is direct, clear, and under 120 words while keeping every concrete fact and its original tone.",
        tags = "starter,writing",
    ),
    StarterPrompt(
        id = "starter-08-draft-reply",
        title = "Draft a Clear Reply",
        body = "Draft one ready-to-send reply to the message I paste below. Match its tone, answer the core ask first, and make the next step unmistakable.",
        tags = "starter,writing",
    ),
    StarterPrompt(
        id = "starter-09-open-url",
        title = "Open a URL Safely",
        body = "Inspect the URL I paste below, display the full destination domain and path clearly, and ask for my explicit confirmation before calling open_url. Do not open any URL until I confirm.",
        tags = "starter,action",
    ),
    StarterPrompt(
        id = "starter-10-eod-wrap",
        title = "End-of-Day Wrap-Up",
        body = "Check get_time and battery_status, use recall to review notes from today, and list 3 concrete carry-over priorities for tomorrow.",
        tags = "starter,daily",
    ),
)

/** Minimal persistence flag seam so [StarterPromptPackSeeder] is directly unit-testable on the JVM. */
interface StarterPackFlagStore {
    fun isSeeded(): Boolean
    fun markSeeded()
}

private class PrefsStarterPackFlagStore(context: Context) : StarterPackFlagStore {
    private val prefs = context.getSharedPreferences(
        StarterPromptPackSeeder.PREFS,
        Context.MODE_PRIVATE,
    )

    override fun isSeeded(): Boolean = prefs.getBoolean(StarterPromptPackSeeder.KEY_SEEDED, false)

    override fun markSeeded() {
        prefs.edit().putBoolean(StarterPromptPackSeeder.KEY_SEEDED, true).apply()
    }
}

/** One-time, fail-soft seeder that inserts [STARTER_PROMPT_PACK] into the existing [ImeDao] `saved_prompts` table. */
object StarterPromptPackSeeder {
    private const val TAG = "StarterPromptPack"
    const val PREFS = "lattice_ime_db_upgrades"
    const val KEY_SEEDED = "starter_prompt_pack_v1_seeded"

    /** Returns `true` when already seeded or newly seeded; returns `false` on any storage error without throwing. */
    suspend fun seedIfNeeded(
        dao: ImeDao,
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = seedIfNeeded(
        findById = { dao.promptById(it) },
        upsert = { dao.upsertPrompt(it) },
        flags = PrefsStarterPackFlagStore(context),
        nowMs = nowMs,
        onError = { err -> Log.w(TAG, "starter prompt pack seed skipped: ${err.javaClass.simpleName}") },
    )

    /** Pure-JVM overload used by unit tests (and internally by [seedIfNeeded]). */
    suspend fun seedIfNeeded(
        findById: suspend (String) -> SavedPromptEntity?,
        upsert: suspend (SavedPromptEntity) -> Unit,
        flags: StarterPackFlagStore,
        nowMs: Long = System.currentTimeMillis(),
        onError: (Throwable) -> Unit = {},
    ): Boolean = runCatching {
        if (flags.isSeeded()) return@runCatching true
        for (prompt in STARTER_PROMPT_PACK) {
            if (findById(prompt.id) != null) continue
            upsert(
                SavedPromptEntity(
                    id = prompt.id,
                    title = prompt.title,
                    body = prompt.body,
                    tags = prompt.tags,
                    createdAt = nowMs,
                    updatedAt = nowMs,
                    sourceHash = sha256(prompt.body),
                ),
            )
        }
        flags.markSeeded()
        true
    }.getOrElse { err ->
        onError(err)
        false
    }
}
