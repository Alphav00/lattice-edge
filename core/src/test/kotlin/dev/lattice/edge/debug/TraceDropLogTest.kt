package dev.lattice.edge.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceDropLogTest {
    @Test
    fun trace_drop_records_structured_event_in_log_persist_and_sink() {
        var persisted: List<DebugEvent> = emptyList()
        val sunk = mutableListOf<DebugEvent>()
        val log = DebugLog(
            persist = { persisted = it },
            sink = { sunk += it },
            clock = { 1_765_612_345_678L },
        )

        val entry = TraceDropLog(
            toolName = "mcp_srv__query",
            reason = TraceDropReason.TIMED_OUT,
            reasonCode = "timed_out",
            argChars = 42,
            durationMs = 5_001L,
            atMillis = 1_765_612_345_678L,
        )
        val recorded = log.recordTraceDrop(entry)

        assertEquals(DebugLog.TRACE_DROP_KIND, recorded.kind)
        assertEquals(5_001L, recorded.durationMs)
        assertEquals("level=TRACE tool=mcp_srv__query reason=TIMED_OUT code=timed_out argChars=42", recorded.detail)
        assertEquals(listOf(recorded), log.events.value)
        assertEquals(listOf(recorded), persisted)
        assertEquals(listOf(recorded), sunk)

        val roundTripped = JournalFormat.decode(JournalFormat.encode("sess1", recorded))!!
        assertEquals(DebugLog.TRACE_DROP_KIND, roundTripped.event.kind)
        assertEquals(recorded.detail, roundTripped.event.detail)
    }

    @Test
    fun trace_drop_redacts_secrets_and_pii_before_entering_debug_log() {
        val log = DebugLog(clock = { 42_000L })
        val entry = TraceDropLog(
            toolName = "web_fetch",
            reason = TraceDropReason.REJECTED,
            reasonCode = "not_run",
            argChars = 128,
            durationMs = 7L,
            atMillis = 42_000L,
            detail = "Authorization: Bearer super_secret_tok api_key=sk-123456 email user@example.com https://alice:pw@example.com/q?token=xyz card 4111 1111 1111 1111",
        )
        val recorded = log.recordTraceDrop(entry)
        val text = DebugLog.asText(log.events.value)
        val jsonLine = JournalFormat.encode("sess1", recorded)

        for (leak in listOf("super_secret_tok", "sk-123456", "user@example.com", "alice:pw", "token=xyz", "4111 1111 1111 1111")) {
            assertFalse("raw secret leaked in DebugLog: $leak", leak in text)
            assertFalse("raw secret leaked in JournalFormat: $leak", leak in jsonLine)
        }
        assertTrue("expected [redacted] in detail: ${recorded.detail}", "[redacted]" in recorded.detail)
        assertTrue("expected [email] in detail: ${recorded.detail}", "[email]" in recorded.detail)
    }

    @Test
    fun trace_drop_sanitizes_control_characters_in_tokens() {
        val entry = TraceDropLog(
            toolName = "bad\ntool\tname",
            reason = TraceDropReason.DROPPED,
            reasonCode = "cancelled\rnow",
            argChars = -5,
            durationMs = -10L,
            atMillis = 99L,
        )
        val ev = entry.toDebugEvent()
        assertFalse('\n' in ev.detail || '\r' in ev.detail || '\t' in ev.detail)
        assertEquals(0L, ev.durationMs)
        assertTrue("argChars=0" in ev.detail)
        assertTrue("reason=DROPPED" in ev.detail)
    }
}
