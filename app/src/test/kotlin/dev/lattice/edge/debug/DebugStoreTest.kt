package dev.lattice.edge.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executor

class DebugStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Runs queued work only when the test says so, like a busy background thread. */
    private class ManualExecutor : Executor {
        val queue = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { queue += command }
        fun runAll() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }

    @Test
    fun a_burst_of_events_writes_the_file_once_with_the_newest_list() {
        val io = ManualExecutor()
        val file = File(tmp.root, "debug-events.tsv")
        val store = DebugStore(file, io)
        val log = DebugLog(persist = store::save)
        repeat(1_000) { log.add("done", durationMs = it.toLong(), atMillis = 1_000L + it) }
        assertTrue("nothing written on the caller's thread", !file.exists())
        io.runAll()
        assertEquals(1, store.writes.get())
        assertEquals(log.events.value, store.load())
        log.add("route", atMillis = 5_000)
        io.runAll()
        assertEquals(2, store.writes.get())
        assertEquals("route", store.load().first().kind)
    }

    @Test
    fun saved_events_come_back_after_a_restart_without_a_main_thread_read() {
        val file = File(tmp.root, "debug-events.tsv")
        val first = ManualExecutor()
        val before = DebugStore(file, first)
        val old = DebugLog(persist = before::save)
        old.add("crash", atMillis = 1_000); old.add("done", atMillis = 2_000)
        first.runAll()

        val io = ManualExecutor()
        val store = DebugStore(file, io)
        val log = DebugLog(persist = store::save).also { store.loadInto(it) }
        log.add("startup", atMillis = 3_000)
        assertEquals("the file is not read until the store's thread runs", listOf("startup"), log.events.value.map { it.kind })
        io.runAll()
        assertEquals(listOf("startup", "done", "crash"), log.events.value.map { it.kind })
        assertEquals(log.events.value, store.load())
    }

    @Test
    fun strict_mode_sites_are_counted_and_ranked() {
        StrictModeWatch.reset()
        repeat(3) { StrictModeWatch.siteHit("DiskRead", "chat.ChatRepository.send:10") }
        StrictModeWatch.siteHit("Network", "tools.Fetch.run:5")
        assertEquals(4, StrictModeWatch.total())
        assertEquals(
            listOf(StrictModeWatch.Site("DiskRead", "chat.ChatRepository.send:10", 3), StrictModeWatch.Site("Network", "tools.Fetch.run:5", 1)),
            StrictModeWatch.top(),
        )
        StrictModeWatch.reset()
        assertEquals(0, StrictModeWatch.total())
    }
}
