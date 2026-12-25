package dev.lattice.edge.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JournalTest {
    private val session = "k3j9x"

    @Test
    fun a_line_round_trips_with_quotes_backslashes_and_control_characters() {
        val e = DebugEvent(1_765_612_345_678L, "error", "OWUI", 4200, "say \"hi\" C:\\tmp\u0001 done")
        val back = JournalFormat.decode(JournalFormat.encode(session, e))!!
        assertEquals(session, back.session)
        assertEquals(e.copy(detail = "say \"hi\" C:\\tmp\u0001 done"), back.event)
    }

    @Test
    fun a_line_without_optional_fields_round_trips() {
        val e = DebugEvent(5L, "crash_native")
        assertEquals(e, JournalFormat.decode(JournalFormat.encode(session, e))!!.event)
        assertEquals("{\"v\":1,\"s\":\"k3j9x\",\"t\":5,\"k\":\"crash_native\"}", JournalFormat.encode(session, e))
    }

    @Test
    fun a_line_is_one_physical_line() {
        val line = JournalFormat.encode(session, DebugEvent(1L, "error", detail = "a\nb\r\nc\td"))
        assertFalse('\n' in line || '\r' in line)
    }

    @Test
    fun a_half_written_or_foreign_line_is_skipped() {
        val line = JournalFormat.encode(session, DebugEvent(1L, "done", "GEMMA", 9, "ok"))
        assertNull(JournalFormat.decode(line.dropLast(1)))
        assertNull(JournalFormat.decode(line.take(20)))
        assertNull(JournalFormat.decode(""))
        assertNull(JournalFormat.decode("not json"))
    }

    @Test
    fun text_fields_are_masked_and_cut() {
        val long = "x".repeat(JournalFormat.MAX_TEXT * 2)
        val card = JournalFormat.decode(JournalFormat.encode(session, DebugEvent(1L, "error", detail = "card 4111 1111 1111 1111 failed")))!!
        assertEquals("card [number] failed", card.event.detail)
        val mail = JournalFormat.decode(JournalFormat.encode(session, DebugEvent(1L, "error", detail = "to a.b@example.com failed")))!!
        assertEquals("to [email] failed", mail.event.detail)
        val url = JournalFormat.decode(JournalFormat.encode(session, DebugEvent(1L, "error", detail = "GET https://user:pw@host.example/v1/chat?token=abc&q=hello 500")))!!
        assertEquals("GET https://host.example/v1/chat?[query]", url.event.detail.substringBefore(" 500").trim())
        assertFalse("pw" in url.event.detail || "abc" in url.event.detail || "hello" in url.event.detail)
        val cut = JournalFormat.decode(JournalFormat.encode(session, DebugEvent(1L, "error", detail = long)))!!
        assertEquals(JournalFormat.MAX_TEXT, cut.event.detail.length)
    }

    @Test
    fun file_names_are_by_utc_day_and_parse_back() {
        // 2026-12-13T23:59:59Z and one second later.
        assertEquals("events-2026-12-13.jsonl", JournalFormat.fileName(1_797_206_399_000L))
        assertEquals("events-2026-12-14.jsonl", JournalFormat.fileName(1_797_206_400_000L))
        assertEquals("2026-12-13", JournalFormat.dayOf("events-2026-12-13.jsonl"))
        assertNull(JournalFormat.dayOf("events-2026-12-13.jsonl.tmp"))
        assertNull(JournalFormat.dayOf("notes.txt"))
        assertNull(JournalFormat.dayOf("events-today.jsonl"))
    }

    @Test
    fun a_file_stops_growing_at_the_cap() {
        assertTrue(JournalPolicy.canAppend(0, 200))
        assertTrue(JournalPolicy.canAppend(JournalPolicy.MAX_FILE_BYTES - 200, 200))
        assertFalse(JournalPolicy.canAppend(JournalPolicy.MAX_FILE_BYTES - 199, 200))
    }

    @Test
    fun days_past_the_limit_go_and_foreign_files_are_never_listed() {
        val files = mapOf(
            "events-2026-11-20.jsonl" to 10L,
            "events-2026-11-29.jsonl" to 10L, // exactly 14 days before 12-13: kept
            "events-2026-12-13.jsonl" to 10L,
            "meta.json" to 10L,
        )
        assertEquals(listOf("events-2026-11-20.jsonl"), JournalPolicy.toDelete(files, "events-2026-12-13.jsonl"))
    }

    @Test
    fun the_oldest_days_go_until_the_rest_fit_but_the_newest_stays() {
        val big = JournalPolicy.MAX_TOTAL_BYTES / 3 + 1
        val files = mapOf(
            "events-2026-12-11.jsonl" to big,
            "events-2026-12-12.jsonl" to big,
            "events-2026-12-13.jsonl" to big,
        )
        assertEquals(listOf("events-2026-12-11.jsonl"), JournalPolicy.toDelete(files, "events-2026-12-13.jsonl"))
        val one = mapOf("events-2026-12-13.jsonl" to JournalPolicy.MAX_TOTAL_BYTES * 2)
        assertTrue(JournalPolicy.toDelete(one, "events-2026-12-13.jsonl").isEmpty())
    }

    @Test
    fun the_log_hands_each_new_event_to_the_sink_but_not_a_clear() {
        val seen = mutableListOf<DebugEvent>()
        val log = DebugLog(sink = { seen += it })
        log.add("route", "NANO", atMillis = 1)
        log.add("done", "NANO", 5, atMillis = 2)
        log.clear()
        assertEquals(listOf("route", "done"), seen.map { it.kind })
    }

    @Test
    fun a_sink_that_throws_does_not_break_the_log() {
        val log = DebugLog(sink = { error("disk full") })
        log.add("route", atMillis = 1)
        assertEquals(1, log.events.value.size)
    }

    @Test
    fun a_cut_journal_value_is_marked() {
        val e = DebugEvent(1L, "error", detail = "x".repeat(JournalFormat.MAX_TEXT * 2))
        val back = JournalFormat.decode(JournalFormat.encode(session, e))!!
        assertEquals(JournalFormat.MAX_TEXT, back.event.detail.length)
        assertTrue(back.event.detail.endsWith("…"))
    }
}
