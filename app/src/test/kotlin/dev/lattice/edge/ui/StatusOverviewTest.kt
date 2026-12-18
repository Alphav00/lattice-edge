package dev.lattice.edge.ui

import dev.lattice.edge.debug.DebugEvent
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.router.RouteDecision
import dev.lattice.edge.ui.components.SignalRoute
import dev.lattice.edge.ui.theme.SignalKind
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusOverviewTest {
    private fun voice(onDevice: String? = null) = VoiceBackendUi(onDeviceEngine = onDevice)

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
        val t = enginesOverview(mapOf(EngineId.NANO to false, EngineId.GEMMA to true, EngineId.GGUF to true))
        assertEquals("2 of 3 ready", t.detail)
        assertEquals(SignalRoute.LOCAL, t.route)
        assertNull(t.signal)
        assertFalse(t.busy)
    }

    @Test fun engines_idle_with_fault_when_all_known_are_offline() {
        val t = enginesOverview(mapOf(EngineId.NANO to false, EngineId.GEMMA to false, EngineId.GGUF to false))
        assertEquals("Offline", t.state)
        assertEquals(SignalRoute.IDLE, t.route)
        assertEquals(SignalKind.FAULT, t.signal)
    }

    @Test fun engines_busy_while_one_is_still_checking() {
        val t = enginesOverview(mapOf(EngineId.NANO to false))
        assertTrue(t.busy)
        assertNull(t.signal)
        assertEquals("0 of 1 ready, 1 checking", t.detail)
    }

    @Test fun voice_on_device_shows_the_engine() {
        val t = voiceOverview(voice(onDevice = "Speech Services by Google"))
        assertEquals(SignalRoute.LOCAL, t.route)
        assertEquals("Speech Services by Google", t.detail)
        assertEquals("Engine not started", voiceOverview(voice()).detail)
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
        assertEquals("No reply yet", none.state)
        assertEquals(SignalRoute.IDLE, none.route)

        val d = RouteDecision(listOf(EngineId.GGUF, EngineId.GEMMA), "tools needed", needsTools = true, atMillis = 42)
        val t = lastRouteOverview(d) { at -> "t$at" }
        assertEquals("GGUF", t.state)
        assertEquals("At t42", t.detail)
        assertEquals(SignalRoute.LOCAL, t.route)
        assertEquals("Last route: GGUF. At t42", t.spoken)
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
