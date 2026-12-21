package dev.lattice.edge.context

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadContextStoreTest {
    private val pkg = "com.google.android.apps.messaging"

    @Test fun same_message_from_notification_and_scroll_reader_is_kept_once() = runTest {
        val s = ThreadContextStore(dedupWindowMs = 5_000L)
        assertTrue(s.upsertMessages(pkg, "Office", listOf(ThreadMessage("Dispatch", "Valve is leaking", 1_000_000L, false))))
        assertFalse(s.upsertMessages(pkg, "Office", listOf(ThreadMessage("dispatch", "Valve is leaking  ", 1_001_500L, false, MessageSource.ACCESSIBILITY_DELTA))))
        assertEquals(1, s.snapshotEnvelope(pkg, "Office").recentMessages.size)
    }

    @Test fun same_text_outside_the_window_is_a_new_message() = runTest {
        val s = ThreadContextStore(dedupWindowMs = 5_000L)
        s.upsertMessages(pkg, "Office", listOf(ThreadMessage("A", "ok", 0L, false)))
        assertTrue(s.upsertMessages(pkg, "Office", listOf(ThreadMessage("A", "ok", 5_001L, false))))
        assertEquals(2, s.snapshotEnvelope(pkg, "Office").recentMessages.size)
    }

    @Test fun own_messages_are_history_but_never_a_trigger() = runTest {
        val s = ThreadContextStore()
        assertFalse(s.upsertMessages(pkg, "Office", listOf(ThreadMessage("SELF", "On my way", 2L, true))))
        assertEquals(1, s.snapshotEnvelope(pkg, "Office").recentMessages.size)
    }

    @Test fun per_thread_cap_keeps_the_newest() = runTest {
        val s = ThreadContextStore(maxMessagesPerThread = 3)
        s.upsertMessages(pkg, "T", (1..5).map { ThreadMessage("A", "m$it", it * 10_000L, false) })
        assertEquals(listOf("m3", "m4", "m5"), s.snapshotEnvelope(pkg, "T").recentMessages.map { it.text })
    }

    @Test fun least_recently_used_thread_is_dropped() = runTest {
        val s = ThreadContextStore(maxTrackedThreads = 2)
        s.upsertMessages(pkg, "a", listOf(ThreadMessage("A", "1", 1L, false)))
        s.upsertMessages(pkg, "b", listOf(ThreadMessage("B", "2", 2L, false)))
        s.snapshotEnvelope(pkg, "a") // touch a
        s.upsertMessages(pkg, "c", listOf(ThreadMessage("C", "3", 3L, false)))
        assertTrue(s.snapshotEnvelope(pkg, "b").recentMessages.isEmpty())
        assertEquals(1, s.snapshotEnvelope(pkg, "a").recentMessages.size)
    }

    @Test fun blank_input_is_refused_and_latest_thread_is_found() = runTest {
        val s = ThreadContextStore()
        assertFalse(s.upsertMessages("", "t", listOf(ThreadMessage("A", "x", 1L, false))))
        assertFalse(s.upsertMessages(pkg, "t", listOf(ThreadMessage("A", "   ", 1L, false))))
        assertNull(s.latestThread(pkg))
        s.upsertMessages(pkg, "old", listOf(ThreadMessage("A", "x", 1L, false)))
        s.upsertMessages(pkg, "new", listOf(ThreadMessage("B", "y", 9L, false)))
        assertEquals("new", s.latestThread(pkg))
    }
}
