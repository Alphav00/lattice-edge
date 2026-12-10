package dev.lattice.edge.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenContextPayloadTest {

    @Test
    fun `bounded truncates oversized UTF-8 text cleanly at 32 KiB`() {
        val oversized = "é".repeat(20_000) // 40,000 UTF-8 bytes
        val payload = ScreenContextPayload.bounded(
            packageName = "com.example.notes",
            redactedText = oversized,
            nodeCount = 12,
            capturedAtEpochMs = 1_700_000_000_000L,
        )
        assertTrue(payload.utf8ByteSize() <= ScreenContextPayload.MAX_TEXT_BYTES)
        assertTrue(payload.ephemeral)
        assertEquals(12, payload.sha256_12.length)
    }

    @Test
    fun `sha256_12 is deterministic across identical inputs`() {
        val a = ScreenContextPayload.bounded("pkg.a", "hello world", 3, 42L)
        val b = ScreenContextPayload.bounded("pkg.a", "hello world", 3, 42L)
        assertEquals(a.sha256_12, b.sha256_12)
    }

    @Test
    fun `copy that swaps approved text without rehash is rejected`() {
        val approved = ScreenContextPayload.bounded("pkg.a", "approved text", 3, 42L)

        assertThrows(IllegalArgumentException::class.java) {
            approved.copy(redactedText = "swapped text")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ScreenContextPayload(
                packageName = "pkg.a",
                redactedText = "swapped text",
                nodeCount = 3,
                capturedAtEpochMs = 42L,
                sha256_12 = approved.sha256_12,
            )
        }
        assertEquals(approved, approved.copy())
    }

    @Test
    fun `1-slot conflated buffer overwrites and clears on take`() {
        val buffer = ScreenContextBuffer()
        val first = ScreenContextPayload.bounded("pkg.one", "first", 1, 100L)
        val second = ScreenContextPayload.bounded("pkg.two", "second", 2, 200L)

        buffer.put(first)
        buffer.put(second)

        assertEquals(second, buffer.peek())
        val taken = buffer.take()
        assertNotNull(taken)
        assertEquals("second", taken?.redactedText)
        assertNull(buffer.peek())
        assertNull(buffer.take())
    }
}
