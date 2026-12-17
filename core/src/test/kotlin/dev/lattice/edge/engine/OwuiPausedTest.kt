package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** WO-B2: a paused Open WebUI engine sends nothing on its own; only an explicit connection test may. */
class OwuiPausedTest {
    private var requests = 0
    private var configReads = 0

    // Test-only dummy values; not real credentials. Every request is counted and refused before the network.
    private val client = OkHttpClient.Builder().addInterceptor { requests++; throw java.io.IOException("blocked in test") }.build()

    private var generation = 0L

    private fun engine(paused: Boolean) = engine { paused }

    private fun engine(paused: () -> Boolean) = OwuiEngine(
        configProvider = {
            configReads++
            OwuiConfig("https://owui.invalid", "test-client-id.access", "test-client-secret", "test-owui-key", "llama3")
        },
        toolRunner = null,
        client = client,
        paused = { paused() },
        pauseGeneration = { generation },
    )

    @Test fun paused_is_unavailable_without_a_request() = runTest {
        val e = engine(paused = true)
        assertFalse(e.available())
        assertEquals(0, requests)
        assertEquals(0, configReads)
    }

    @Test fun paused_lists_no_models_without_a_request() = runTest {
        assertTrue(engine(paused = true).listModels().isEmpty())
        assertEquals(0, requests)
    }

    @Test fun paused_stream_ends_with_the_paused_error() = runTest {
        val events = engine(paused = true).stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals(listOf<ChatEvent>(ChatEvent.Error(OwuiEngine.PAUSED)), events)
        assertEquals(0, requests)
    }

    @Test fun test_connection_still_runs_while_paused() = runTest {
        val r = engine(paused = true).testConnection()
        assertFalse(r.ok)
        assertEquals(1, requests)
    }

    @Test fun unpaused_health_check_does_ask_the_server() = runTest {
        assertFalse(engine(paused = false).available())
        assertEquals(1, requests)
    }

    /** Gemini finding 3: a health answer from before a pause change is dropped, on every engine instance. */
    @Test fun a_pause_change_drops_the_cached_health_answer() = runTest {
        var paused = false
        val e = engine { paused }
        assertFalse(e.available())
        assertFalse(e.available())
        assertEquals("second check is served from the 30 s cache", 1, requests)
        paused = true; generation++
        assertFalse(e.available())
        paused = false; generation++
        assertFalse(e.available())
        assertEquals("the check after the pause ends asks the server again", 2, requests)
    }
}
