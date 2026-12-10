package dev.lattice.edge.ui

import dev.lattice.edge.debug.DebugEvent
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.router.RouteDecision
import dev.lattice.edge.tts.ChatterboxStatus
import dev.lattice.edge.tts.NeuralDelegate
import dev.lattice.edge.tts.NeuralLoad
import dev.lattice.edge.tts.NeuralStatus
import dev.lattice.edge.tts.NeuralTtsModel
import dev.lattice.edge.ui.components.SignalRoute
import dev.lattice.edge.ui.theme.SignalKind
import java.io.File
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusOverviewTest {
    private fun voice(chosen: Boolean, health: ChatterboxStatus? = null, onDevice: String? = null) = VoiceBackendUi(
        endpoint = "https://voice.example", cfTokenSaved = true, apiKeySaved = true,
        chosen = chosen, health = health, onDeviceEngine = onDevice,
    )

    @Test fun debug_tag_errors_get_the_fault_mark() {
        listOf(
            "error", "crash", "crash_native", "crash_java", "anr", "init_failure",
            "signaled", "excessive_resources", "low_memory",
        ).forEach { kind -> assertEquals(kind, "[ERROR]" to SignalKind.FAULT, debugTag(kind)) }
    }

    @Test fun debug_tag_fallback_gets_the_caution_mark() {
        assertEquals("[FALLBACK]" to SignalKind.CAUTION, debugTag("fallback"))
    }

    @Test fun debug_tag_everything_else_is_ok_with_no_mark() {
        listOf("route", "first_token", "done", "engine_state", "exit_user", "").forEach { kind ->
            assertEquals(kind, "[OK]" to null, debugTag(kind))
        }
    }

    @Test fun audit_time_is_hours_minutes_seconds() {
        assertEquals("01:02:03", auditTime(3_723_000L, TimeZone.getTimeZone("UTC")))
        val shared = auditTimeFormat(TimeZone.getTimeZone("UTC"))
        assertEquals("01:02:03", shared.format(java.util.Date(3_723_000L)))
        assertEquals("00:00:00", shared.format(java.util.Date(0L)))
    }

    @Test fun audit_detail_lists_kind_engine_duration_and_detail() {
        assertEquals(
            "fallback  GEMMA  20013 ms  no reply within 20 s",
            auditDetail(DebugEvent(0, "fallback", "GEMMA", 20_013, "no reply within 20 s")),
        )
        assertEquals("route", auditDetail(DebugEvent(0, "route")))
    }

    @Test fun engines_checking_before_any_probe_answers() {
        val t = enginesOverview(emptyMap())
        assertEquals("Checking", t.state)
        assertEquals(SignalRoute.IDLE, t.route)
        assertNull(t.signal)
        assertTrue(t.busy)
        assertEquals("Probing engines", t.detail)
    }

    @Test fun engines_local_when_an_on_device_engine_is_ready() {
        val t = enginesOverview(mapOf(EngineId.NANO to false, EngineId.GEMMA to true, EngineId.GGUF to true, EngineId.OWUI to true))
        assertEquals("3 of 4 ready", t.detail)
        assertEquals(SignalRoute.LOCAL, t.route)
        assertNull(t.signal)
        assertFalse(t.busy)
    }

    @Test fun engines_remote_when_only_open_webui_is_ready() {
        val t = enginesOverview(mapOf(EngineId.NANO to false, EngineId.GEMMA to false, EngineId.OWUI to true))
        assertEquals("Remote only", t.state)
        assertEquals("1 of 3 ready", t.detail)
        assertEquals(SignalRoute.REMOTE, t.route)
        assertNull(t.signal)
    }

    @Test fun engines_idle_with_fault_when_all_known_are_offline() {
        val t = enginesOverview(mapOf(EngineId.NANO to false, EngineId.GEMMA to false, EngineId.OWUI to false))
        assertEquals("Offline", t.state)
        assertEquals(SignalRoute.IDLE, t.route)
        assertEquals(SignalKind.FAULT, t.signal)
    }

    @Test fun engines_busy_while_one_is_still_checking() {
        val t = enginesOverview(mapOf(EngineId.NANO to false, EngineId.GEMMA to false))
        assertTrue(t.busy)
        assertNull(t.signal)
        assertEquals("0 of 2 ready, 1 checking", t.detail)
    }

    @Test fun voice_chatterbox_health() {
        val checking = voiceOverview(voice(chosen = true))
        assertTrue(checking.busy)
        assertNull(checking.signal)

        val online = voiceOverview(voice(chosen = true, health = ChatterboxStatus.ONLINE))
        assertEquals(SignalRoute.REMOTE, online.route)
        assertNull(online.signal)
        assertFalse(online.busy)

        val offline = voiceOverview(voice(chosen = true, health = ChatterboxStatus.OFFLINE))
        assertEquals(SignalRoute.REMOTE, offline.route)
        assertEquals(SignalKind.FAULT, offline.signal)
        assertEquals("Offline", offline.state)
    }

    @Test fun voice_private_mode_and_not_configured_get_caution_not_fault() {
        val blocked = voiceOverview(voice(chosen = true, health = ChatterboxStatus.BLOCKED_PRIVATE))
        assertEquals(SignalKind.CAUTION, blocked.signal)
        assertEquals("Blocked by private mode", blocked.state)
        val unset = voiceOverview(voice(chosen = true, health = ChatterboxStatus.NOT_CONFIGURED))
        assertEquals(SignalKind.CAUTION, unset.signal)
        assertEquals(SignalRoute.REMOTE, unset.route)
    }

    @Test fun voice_signal_maps_every_chatterbox_state() {
        assertNull(voiceSignal(ChatterboxStatus.ONLINE))
        assertEquals(SignalKind.CAUTION, voiceSignal(ChatterboxStatus.BLOCKED_PRIVATE))
        assertEquals(SignalKind.CAUTION, voiceSignal(ChatterboxStatus.NOT_CONFIGURED))
        listOf(
            ChatterboxStatus.OFFLINE, ChatterboxStatus.TIMEOUT, ChatterboxStatus.ACCESS_DENIED,
            ChatterboxStatus.UNAUTHORIZED, ChatterboxStatus.ERROR,
        ).forEach { s -> assertEquals(s.name, SignalKind.FAULT, voiceSignal(s)) }
    }

    @Test fun voice_on_device_shows_the_engine() {
        val t = voiceOverview(voice(chosen = false, onDevice = "Speech Services by Google"))
        assertEquals(SignalRoute.LOCAL, t.route)
        assertEquals("Speech Services by Google", t.detail)
        assertEquals("Engine not started", voiceOverview(voice(chosen = false)).detail)
    }

    /** #125: the neural voice's state is the tile's detail when it speaks; a failed one is a caution. */
    @Test fun voice_tile_shows_the_neural_voice() {
        val load = NeuralLoad(NeuralTtsModel.KOKORO_GPU, File("kokoro_int8_gpu_fp16.litertlm"), NeuralDelegate.GPU)
        val ready = voiceOverview(voice(chosen = false).copy(neural = NeuralStatus.Ready(load), neuralSpeaks = true))
        assertEquals("Neural", ready.state)
        assertEquals("Kokoro on GPU", ready.detail)
        assertEquals(SignalRoute.LOCAL, ready.route)
        assertFalse(ready.busy)
        assertTrue(voiceOverview(voice(chosen = false).copy(neural = NeuralStatus.Loading(load), neuralSpeaks = true)).busy)

        val failedNeural = NeuralStatus.Failed("load failed: UnsatisfiedLinkError")
        val failed = voiceOverview(voice(chosen = false).copy(neural = failedNeural, neuralChosen = true))
        assertEquals("On-device", failed.state)
        assertEquals(SignalKind.CAUTION, failed.signal)
        // After switching to the system voice, the earlier neural failure is no longer a caution.
        val system = voiceOverview(voice(chosen = false, onDevice = "Speech Services by Google").copy(neural = failedNeural))
        assertEquals("On-device", system.state)
        assertNull(system.signal)
        assertEquals("Speech Services by Google", system.detail)

        assertEquals("No model (import one in Settings)", neuralReadout(NeuralStatus.Missing))
        assertEquals("Failed: speech failed: IllegalStateException", neuralReadout(NeuralStatus.Failed("speech failed: IllegalStateException")))
    }

    @Test fun voice_null_is_safe() {
        val t = voiceOverview(null)
        assertEquals(StatusSection.VOICE, t.section)
        assertNull(t.signal)
        assertFalse(t.busy)
    }

    @Test fun network_offline_has_caution_and_no_route() {
        val off = networkOverview(false)
        assertNull(off.route)
        assertEquals(SignalKind.CAUTION, off.signal)
        val on = networkOverview(true)
        assertNull(on.route)
        assertNull(on.signal)
    }

    @Test fun last_route_first_engine_and_time() {
        val none = lastRouteOverview(null) { "never" }
        assertEquals("None yet", none.state)
        assertEquals(SignalRoute.IDLE, none.route)

        val d = RouteDecision(listOf(EngineId.OWUI, EngineId.GEMMA), "tools needed", needsTools = true, atMillis = 42)
        val t = lastRouteOverview(d) { at -> "t$at" }
        assertEquals(EngineId.OWUI.label, t.state)
        assertEquals("At t42", t.detail)
        assertEquals(SignalRoute.REMOTE, t.route)
        assertEquals("Last route: ${EngineId.OWUI.label}. At t42", t.spoken)
    }

    @Test fun litertlm_ready_text_preserves_gpu_mtp_and_strips_parenthetical_notes() {
        assertEquals("Ready (GPU)", litertlmReadyText("Ready on GPU"))
        assertEquals("Ready (GPU + MTP)", litertlmReadyText("Ready on GPU + MTP"))
        assertEquals(
            "Ready (GPU + MTP)",
            litertlmReadyText("Ready on GPU + MTP (NPU skipped: it failed before on this model and system build)"),
        )
        assertEquals("Ready (NPU)", litertlmReadyText("Ready on NPU (sampling settings not applied)"))
        assertEquals("Ready (CPU)", litertlmReadyText("Ready on CPU (fallback from GPU: boom)"))
        assertEquals("Ready", litertlmReadyText("Not loaded"))
        assertEquals("Ready", litertlmReadyText("Ready on "))
    }
}
