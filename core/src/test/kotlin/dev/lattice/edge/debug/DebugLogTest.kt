package dev.lattice.edge.debug

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.router.RouteDecision
import dev.lattice.edge.router.RouterEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class DebugLogTest {
    @Test
    fun keeps_newest_first_and_caps_at_capacity() {
        val log = DebugLog(capacity = 3)
        for (i in 1..5) log.add("done", "GEMMA", durationMs = i.toLong(), atMillis = i * 1000L)
        assertEquals(listOf(5000L, 4000L, 3000L), log.events.value.map { it.atMillis })
    }

    @Test
    fun encode_then_decode_round_trips_and_strips_tabs_and_newlines() {
        val log = DebugLog()
        log.add("error", "OWUI", 42, "bad\tthing\nhappened", atMillis = 10)
        log.add("crash_native", atMillis = 20)
        val decoded = DebugLog.decode(DebugLog.encode(log.events.value))
        assertEquals(log.events.value, decoded)
        assertEquals("bad thing happened", decoded.first { it.kind == "error" }.detail)
    }

    @Test
    fun decode_skips_lines_that_do_not_parse() {
        assertEquals(1, DebugLog.decode("garbage\n\n5\tdone\tNANO\t7\t").size)
        assertTrue(DebugLog.decode(null).isEmpty())
    }

    @Test
    fun persist_gets_every_change_and_clear_empties() {
        var saved: List<DebugEvent>? = null
        val log = DebugLog(persist = { saved = it })
        log.add("route", "NANO", atMillis = 1)
        assertEquals(1, saved?.size)
        log.clear()
        assertTrue(saved!!.isEmpty())
        assertTrue(log.events.value.isEmpty())
    }

    @Test
    fun last_saved_list_matches_memory_when_two_adds_overlap() {
        val saves = mutableListOf<List<DebugEvent>>()
        val firstSaveStarted = CountDownLatch(1)
        val releaseFirstSave = CountDownLatch(1)
        var firstSaveReleased = false
        val log = DebugLog(persist = { list ->
            if (list.firstOrNull()?.kind == "first" && firstSaveStarted.count > 0) {
                firstSaveStarted.countDown()
                firstSaveReleased = releaseFirstSave.await(5, TimeUnit.SECONDS)
            }
            synchronized(saves) { saves += list }
        })
        val a = thread { log.add("first", atMillis = 1) }
        assertTrue(firstSaveStarted.await(5, TimeUnit.SECONDS))
        val b = thread { log.add("second", atMillis = 2) }
        // b either finishes its add or waits on the log's lock; it must not get past A's held save.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (b.isAlive && b.state != Thread.State.BLOCKED) {
            assertTrue("second add neither finished nor blocked within 5 s", System.nanoTime() < deadline)
            Thread.yield()
        }
        releaseFirstSave.countDown()
        a.join(5_000)
        b.join(5_000)
        assertFalse("first add still running after 5 s", a.isAlive)
        assertFalse("second add still running after 5 s", b.isAlive)
        // Read after join, so thread a's write is visible; an assert inside persist would be swallowed by runCatching.
        assertTrue("first save was not released within 5 s", firstSaveReleased)

        assertEquals(listOf("second", "first"), log.events.value.map { it.kind })
        assertEquals(log.events.value, synchronized(saves) { saves.last() })
    }

    @Test
    fun turn_recorder_logs_route_first_token_fallback_error_and_done_without_reply_text() {
        var now = 1_000L
        val log = DebugLog(clock = { now })
        val turn = TurnRecorder(log, clock = { now })
        turn.on(RouterEvent.Started(EngineId.GEMMA, RouteDecision(listOf(EngineId.GEMMA, EngineId.NANO), "local first", false)))
        now += 20_000
        turn.on(RouterEvent.FellBack(EngineId.GEMMA, EngineId.NANO, "no reply within 20 s"))
        now += 500
        turn.on(RouterEvent.Event(EngineId.NANO, ChatEvent.Token("secret reply text")))
        turn.on(RouterEvent.Event(EngineId.NANO, ChatEvent.Token(" more")))
        now += 1_500
        turn.on(RouterEvent.Event(EngineId.NANO, ChatEvent.Done))

        val byKind = log.events.value.associateBy { it.kind }
        assertEquals("GEMMA > NANO", byKind.getValue("route").detail)
        assertEquals(20_000L, byKind.getValue("fallback").durationMs)
        assertEquals("GEMMA", byKind.getValue("fallback").engine)
        assertEquals(500L, byKind.getValue("first_token").durationMs)
        assertEquals("NANO", byKind.getValue("first_token").engine)
        assertEquals(2_000L, byKind.getValue("done").durationMs)
        assertEquals(1, log.events.value.count { it.kind == "first_token" })
        assertFalse(DebugLog.asText(log.events.value).contains("secret"))
    }

    @Test
    fun a_cut_detail_is_marked_so_a_partial_line_is_never_taken_for_the_whole_one() {
        val log = DebugLog(clock = { 1_000L })
        log.add("error", detail = "x".repeat(DebugLog.MAX_DETAIL + 50))
        val detail = log.events.value.first { it.kind == "error" }.detail
        assertEquals(DebugLog.MAX_DETAIL, detail.length)
        assertTrue(detail.endsWith("…"))
    }

    @Test
    fun a_detail_that_fits_is_never_cut_and_never_marked() {
        val log = DebugLog(clock = { 1_000L })
        log.add("error", detail = "the whole reason")
        assertEquals("the whole reason", log.events.value.first { it.kind == "error" }.detail)
    }

    @Test
    fun a_cut_error_reason_is_marked_too() {
        val log = DebugLog(clock = { 1_000L })
        val turn = TurnRecorder(log, clock = { 1_000L }, maxErrorChars = 10)
        turn.on(RouterEvent.Event(EngineId.NANO, ChatEvent.Error("the engine said a very long thing")))
        val detail = log.events.value.first { it.kind == "error" }.detail
        assertEquals(10, detail.length)
        assertTrue(detail.endsWith("…"))
    }
}
