package dev.lattice.edge.ui

import dev.lattice.edge.debug.DebugEvent
import dev.lattice.edge.engine.PromptPart
import dev.lattice.edge.engine.TurnStats
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.router.RouteDecision
import dev.lattice.edge.tts.TtsProvider
import dev.lattice.edge.ui.components.SignalRoute
import dev.lattice.edge.ui.theme.SignalKind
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
        val t = hubTelemetry(decision, events, streaming = false)
        assertEquals(400L, t.firstTokenMs)
        assertEquals(2_100L, t.replyMs)
        assertFalse(t.streaming)
    }

    @Test fun times_after_a_fallback_include_the_engine_that_failed() {
        // TurnRecorder restarts durationMs at the fall-back; the Hub counts from the turn's route event.
        val events = listOf(
            route,
            DebugEvent(21_000, "fallback", "GEMMA", 20_000, "to OWUI: timed out"),
            DebugEvent(21_500, "first_token", "OWUI", 500),
            DebugEvent(23_000, "done", "OWUI", 2_000),
        )
        val t = hubTelemetry(decision, events, streaming = false)
        assertEquals(20_500L, t.firstTokenMs)
        assertEquals(22_000L, t.replyMs)
    }

    @Test fun streaming_comes_from_chat_and_a_stop_ends_it() {
        val open = listOf(route, DebugEvent(1_300, "first_token", "GEMMA", 300))
        assertTrue(hubTelemetry(decision, open, streaming = true).streaming)
        // A user Stop logs nothing; Chat clears its streaming reply, so the Hub reads not streaming.
        assertFalse(hubTelemetry(decision, open, streaming = false).streaming)
    }

    @Test fun ignores_the_next_turn_and_the_keyboard() {
        val imeInside = DebugEvent(1_200, "first_token", "NANO", 90)
        val next = DebugEvent(4_000, "route", "NANO")
        val imeToken = DebugEvent(4_100, "first_token", "NANO", 90)
        val t = hubTelemetry(decision, listOf(route, imeInside, DebugEvent(1_500, "first_token", "GEMMA", 500), DebugEvent(2_000, "done", "GEMMA", 1_000), next, imeToken), false)
        assertEquals(500L, t.firstTokenMs)
        // A Nano event inside the window is not this turn's (Nano is not in the decision's order).
        assertEquals(200L, hubTelemetry(decision, listOf(route, imeInside, DebugEvent(1_200, "first_token", "GEMMA", 200)), false).firstTokenMs)
        assertNull(hubTelemetry(decision, listOf(route, imeInside), false).firstTokenMs)
    }

    @Test fun reads_trimmed_count_for_the_answering_engine_and_voice_events() {
        val events = listOf(
            route,
            DebugEvent(1_050, "trimmed", "GEMMA", detail = "3 messages left out or cut"),
            DebugEvent(900, "tts_first_audio", "Chatterbox", 1_800),
            DebugEvent(950, "tts_fallback", "Chatterbox", 8_000),
        )
        val t = hubTelemetry(decision, events, false)
        assertEquals(3, t.trimmed)
        assertEquals(1_800L, t.firstAudioMs)
        assertEquals(900L, t.firstAudioAt)
        assertTrue(t.voiceFellBack)
        assertFalse(hubTelemetry(null, listOf(DebugEvent(900, "tts_first_audio", "Chatterbox", 1_800)), false).voiceFellBack)
        // A trim for the engine that then failed does not count for the one that answered.
        val after = events + DebugEvent(1_100, "fallback", "GEMMA", 50, "to OWUI: crashed")
        assertNull(hubTelemetry(decision, after, false).trimmed)
    }

    @Test fun no_decision_means_no_turn() {
        val t = hubTelemetry(null, listOf(route), false)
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
        assertEquals("ROUTE_LOCAL // LiteRT-LM", r.heading)
        assertEquals("Route channel: on-device, LiteRT-LM", r.spokenHeading)
        assertEquals("LITERT-LM · LOCAL", r.first.sub)
        assertEquals(SignalRoute.LOCAL, r.route)
        assertNull(r.signal)
        assertEquals("WHOLE CHAT SENT", r.second.sub)
        assertEquals(SignalKind.CAUTION, telemetryReadout(TelemetryChannel.ROUTE, ui.copy(fellBack = true)).signal)
        assertEquals("400 ms", r.first.value)
        assertEquals("2.1 s", r.second.value)
        assertEquals("DIRECT", r.band)
        val live = telemetryReadout(TelemetryChannel.ROUTE, ui.copy(telemetry = HubTelemetry(streaming = true, trimmed = 2)))
        assertEquals("—", live.second.value)
        assertEquals("${hubNumber(2)} OLDER TURNS LEFT OUT", live.second.sub)
        assertEquals("NO REPLY YET", telemetryReadout(TelemetryChannel.ROUTE, HubUi()).heading)
    }

    @Test fun voice_channel_follows_provider_and_private_mode() {
        val cloud = HubUi(ttsProvider = TtsProvider.CHATTERBOX, telemetry = HubTelemetry(firstAudioMs = 1_800, voiceFellBack = true))
        val r = telemetryReadout(TelemetryChannel.VOICE, cloud.copy(ttsEngine = "Speech Services"))
        assertEquals("1.8 s", r.first.value)
        assertEquals("CHATTERBOX", r.second.sub)
        assertEquals(SignalKind.CAUTION, r.signal)
        assertEquals("CLOUD", r.second.value)
        assertEquals("LAST CHUNK FELL BACK TO SYSTEM VOICE", r.band)
        val priv = telemetryReadout(TelemetryChannel.VOICE, cloud.copy(privateMode = true))
        assertEquals("ON-DEVICE", priv.second.value)
        assertEquals("PRIVATE MODE · ON-DEVICE VOICE", priv.band)
    }

    @Test fun memory_channel_counts_entries() {
        val on = HubUi(memories = 1_240, memoryInChat = true, online = true, routeMode = RouteMode.AUTO)
        val r = telemetryReadout(TelemetryChannel.MEMORY, on)
        assertEquals(hubNumber(1_240), r.first.value)
        assertEquals("ON", r.second.value)
        assertEquals("STORE · CLOUD BY APP RULE", r.band)
        assertNull(r.route)
        assertEquals("STORE · NOT IN CHAT", telemetryReadout(TelemetryChannel.MEMORY, on.copy(memoryInChat = false)).band)
        assertEquals("STORE · ON-DEVICE ONLY", telemetryReadout(TelemetryChannel.MEMORY, on.copy(routeMode = RouteMode.LOCAL)).band)
    }

    @Test fun route_channel_shows_the_turn_stats_line() {
        val stats = TurnStats(
            engine = "GEMMA", parts = mapOf(PromptPart.SYSTEM to 300, PromptPart.MEMORY to 1_200, PromptPart.SCREEN to 900, PromptPart.USER to 40),
            promptTokensEst = 2_440, ttftMs = 1_000, totalMs = 3_000, outputChars = 48,
        )
        val events = listOf(route, DebugEvent(2_000, "first_token", "GEMMA", 1_000), DebugEvent(4_000, "done", "GEMMA", 3_000),
            DebugEvent(4_000, TurnStats.KIND, "GEMMA", 3_000, stats.encode()))
        val t = hubTelemetry(decision, events, streaming = false)
        assertEquals(stats, t.stats)
        val r = telemetryReadout(TelemetryChannel.ROUTE, HubUi(decision = decision, telemetry = t))
        assertEquals("~2.4K PROMPT · MEM 1.2K · SCREEN 900 · ~6.0 TOK/S", r.detail)
        assertNull(telemetryReadout(TelemetryChannel.ROUTE, HubUi(decision = decision, telemetry = t.copy(streaming = true))).detail)
        assertNull(hubTelemetry(decision, events.dropLast(1), false).stats)
    }
}
