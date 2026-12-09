package dev.lattice.edge.ui

import dev.lattice.edge.debug.DebugEvent
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.router.RouteDecision
import dev.lattice.edge.tts.TtsProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HubTelemetryTest {
    private val decision = RouteDecision(listOf(EngineId.GEMMA, EngineId.OWUI), "local first", needsTools = false, atMillis = 1_000)
    private val route = DebugEvent(1_000, "route", "GEMMA")

    @Test fun reads_first_token_and_reply_time_of_this_turn() {
        val events = listOf(route, DebugEvent(1_400, "first_token", "GEMMA", 400), DebugEvent(3_100, "done", "GEMMA", 2_100))
        val t = hubTelemetry(decision, events, nowMillis = 5_000)
        assertEquals(400L, t.firstTokenMs)
        assertEquals(2_100L, t.replyMs)
        assertFalse(t.streaming)
    }

    @Test fun streams_until_done_or_error_and_goes_stale() {
        val open = listOf(route, DebugEvent(1_300, "first_token", "GEMMA", 300))
        assertTrue(hubTelemetry(decision, open, nowMillis = 2_000).streaming)
        assertFalse(hubTelemetry(decision, open + DebugEvent(1_800, "error", "GEMMA", 800), nowMillis = 2_000).streaming)
        assertFalse(hubTelemetry(decision, open, nowMillis = 1_000 + STREAM_STALE_MS + 1).streaming)
    }

    @Test fun ignores_the_next_turn_and_the_keyboard() {
        val next = DebugEvent(4_000, "route", "NANO")
        val imeToken = DebugEvent(4_100, "first_token", "NANO", 90)
        val t = hubTelemetry(decision, listOf(route, DebugEvent(1_500, "first_token", "GEMMA", 500), DebugEvent(2_000, "done", "GEMMA", 1_000), next, imeToken), 5_000)
        assertEquals(500L, t.firstTokenMs)
    }

    @Test fun reads_trimmed_count_and_voice_events() {
        val events = listOf(
            route,
            DebugEvent(1_050, "trimmed", "GEMMA", detail = "3 messages left out or cut"),
            DebugEvent(900, "tts_first_audio", "Chatterbox", 1_800),
            DebugEvent(950, "tts_fallback", "Chatterbox", 8_000),
        )
        val t = hubTelemetry(decision, events, 2_000)
        assertEquals(3, t.trimmed)
        assertEquals(1_800L, t.firstAudioMs)
        assertTrue(t.voiceFellBack)
        assertFalse(hubTelemetry(null, listOf(DebugEvent(900, "tts_first_audio", "Chatterbox", 1_800)), 2_000).voiceFellBack)
    }

    @Test fun no_decision_means_no_turn() {
        val t = hubTelemetry(null, listOf(route), 2_000)
        assertNull(t.firstTokenMs)
        assertFalse(t.streaming)
    }

    @Test fun millis_reads_short_and_long() {
        assertEquals("—", hubMillis(null))
        assertEquals("420 ms", hubMillis(420))
        assertEquals("2.1 s", hubMillis(2_100))
    }

    @Test fun route_channel_shows_this_turn() {
        val ui = HubUi(decision = decision, telemetry = HubTelemetry(firstTokenMs = 400, replyMs = 2_100))
        val r = telemetryReadout(TelemetryChannel.ROUTE, ui)
        assertEquals("ROUTE_LOCAL // gemma", r.heading)
        assertEquals("400 ms", r.first.value)
        assertEquals("2.1 s", r.second.value)
        assertEquals("ON-DEVICE FIRST · DIRECT", r.band)
        val live = telemetryReadout(TelemetryChannel.ROUTE, ui.copy(telemetry = HubTelemetry(streaming = true, trimmed = 2)))
        assertEquals("LIVE", live.second.value)
        assertEquals("2 TRIMMED TO FIT", live.second.sub)
        assertEquals("ROUTE_IDLE // none", telemetryReadout(TelemetryChannel.ROUTE, HubUi()).heading)
    }

    @Test fun voice_channel_follows_provider_and_private_mode() {
        val cloud = HubUi(ttsProvider = TtsProvider.CHATTERBOX, telemetry = HubTelemetry(firstAudioMs = 1_800, voiceFellBack = true))
        val r = telemetryReadout(TelemetryChannel.VOICE, cloud)
        assertEquals("1.8 s", r.first.value)
        assertEquals("CLOUD", r.second.value)
        assertEquals("LAST CHUNK FELL BACK TO SYSTEM VOICE", r.band)
        val priv = telemetryReadout(TelemetryChannel.VOICE, cloud.copy(privateMode = true))
        assertEquals("ON-DEVICE", priv.second.value)
        assertEquals("PRIVATE MODE · ON-DEVICE VOICE", priv.band)
    }

    @Test fun memory_channel_counts_entries() {
        val r = telemetryReadout(TelemetryChannel.MEMORY, HubUi(memories = 1_240, memoryInChat = false, online = true, routeMode = RouteMode.AUTO))
        assertEquals(hubNumber(1_240), r.first.value)
        assertEquals("OFF", r.second.value)
        assertEquals("STORE · CLOUD BY APP RULE", r.band)
    }
}
