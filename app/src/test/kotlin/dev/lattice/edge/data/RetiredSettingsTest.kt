package dev.lattice.edge.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.tts.TtsProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** N1/N2: a settings file written by a build that still had Open WebUI and Chatterbox loads cleanly, then is cleaned once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RetiredSettingsTest {
    private lateinit var ctx: Context
    private lateinit var repo: SettingsRepository

    private val cleared = ArrayList<String>()
    private var tokenCleared = 0
    private val deleted = ArrayList<String>()

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        repo = SettingsRepository(ctx)
        cleared.clear(); tokenCleared = 0; deleted.clear()
        runBlocking {
            repo.store.edit { it.clear() }
            // What an old build left behind, plus settings that still mean something.
            repo.store.edit {
                it[stringPreferencesKey("owui_base_url")] = "https://webui.example"
                it[stringPreferencesKey("owui_model")] = "qwen3:32b"
                it[booleanPreferencesKey("owui_paused")] = true
                it[booleanPreferencesKey("send_phone_tools_to_owui")] = true
                it[stringPreferencesKey("chatterbox_base_url")] = "https://voice.example"
                it[stringPreferencesKey("chatterbox_speech_path")] = "/v1/audio/speech"
                it[stringPreferencesKey("chatterbox_health_path")] = "/health"
                it[stringPreferencesKey("chatterbox_voice_name")] = "chi"
                it[stringPreferencesKey("model_choice")] = "remote:qwen3:32b"
                it[stringPreferencesKey("tts_provider")] = "CHATTERBOX"
                it[stringPreferencesKey("system_prompt")] = "Be brief."
            }
        }
    }

    private suspend fun cleanup() = RetiredSettings.run(
        store = repo.store,
        clearSecrets = { cleared += it },
        clearToken = { tokenCleared++ },
        deleteFile = { deleted += it },
    )

    @Test fun an_old_settings_file_loads_without_error_before_the_cleanup() = runBlocking {
        val s = repo.snapshot()
        // A choice that named the server falls back to Auto; the Chatterbox voice becomes the default on-device one.
        assertEquals(ModelChoice.Auto, s.choice)
        assertEquals(TtsProvider.NEURAL, s.ttsProvider)
        assertEquals("Be brief.", s.systemPrompt)
    }

    @Test fun the_cleanup_removes_only_the_retired_keys_and_keeps_the_rest() = runBlocking {
        val out = cleanup()
        assertEquals(RetiredSettings.PREF_KEYS.size, out.prefKeysRemoved)
        val names = repo.store.data.first().asMap().keys.map { it.name }.toSet()
        RetiredSettings.PREF_KEYS.forEach { assertFalse("$it still stored", it in names) }
        assertTrue("system_prompt" in names)
        assertTrue("model_choice" in names)
        assertEquals("Be brief.", repo.snapshot().systemPrompt)
        assertEquals(RetiredSettings.SECRET_NAMES, cleared)
        assertEquals(RetiredSettings.PREF_FILES, deleted)
    }

    @Test fun the_access_token_goes_when_no_search_address_uses_it() = runBlocking {
        val out = cleanup()
        assertTrue(out.tokenCleared)
        assertEquals(1, tokenCleared)
    }

    @Test fun the_access_token_stays_when_an_https_search_address_is_saved() = runBlocking {
        repo.setSearxngUrl("https://search.example")
        val out = cleanup()
        assertFalse(out.tokenCleared)
        assertEquals(0, tokenCleared)
        assertEquals("https://search.example", repo.snapshot().searxngUrl)
    }

    @Test fun it_runs_once_so_a_token_saved_later_is_never_taken_for_an_old_one() = runBlocking {
        cleanup()
        cleared.clear(); deleted.clear()
        val again = cleanup()
        assertTrue(again.alreadyDone)
        assertEquals(1, tokenCleared)
        assertTrue(cleared.isEmpty())
        assertTrue(deleted.isEmpty())
    }

    @Test fun keep_rule_needs_https() {
        assertTrue(RetiredSettings.keepAccessToken(" https://s.example "))
        assertFalse(RetiredSettings.keepAccessToken(""))
        assertFalse(RetiredSettings.keepAccessToken("http://s.example"))
    }

    @Test fun a_failed_step_leaves_the_flag_unset_so_the_next_start_finishes_the_cleanup() = runBlocking {
        var fail = true
        val failing = runCatching {
            RetiredSettings.run(
                store = repo.store,
                clearSecrets = { if (fail) error("keystore busy") else cleared += it },
                clearToken = { tokenCleared++ },
                deleteFile = { deleted += it },
            )
        }
        assertTrue(failing.isFailure)
        val names = repo.store.data.first().asMap().keys.map { it.name }
        assertFalse(RetiredSettings.DONE_KEY in names)
        assertTrue("owui_base_url" in names)   // nothing was marked finished
        fail = false
        val retry = cleanup()
        assertFalse(retry.alreadyDone)
        assertEquals(RetiredSettings.SECRET_NAMES, cleared)
        assertTrue(RetiredSettings.DONE_KEY in repo.store.data.first().asMap().keys.map { it.name })
    }

    @Test fun keep_rule_ignores_the_case_of_the_scheme() {
        assertTrue(RetiredSettings.keepAccessToken("HTTPS://s.example"))
    }
}
