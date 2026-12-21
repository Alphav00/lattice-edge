package dev.lattice.edge.screen

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureLeaseTest {
    private var released = 0
    private val ends = mutableListOf<PictureLease.End>()
    private val release = { released++; Unit }
    private val onEnd = { e: PictureLease.End -> ends += e; Unit }

    @Test fun `a finished call frees the picture once`() = runTest {
        val out = PictureLease.describe(1_000, release, onEnd) { "a cat" }
        assertEquals("a cat", out)
        assertEquals(1, released)
        assertEquals(listOf(PictureLease.End.FINISHED), ends)
    }

    @Test fun `a call that answers null still frees the picture`() = runTest {
        assertNull(PictureLease.describe<String>(1_000, release, onEnd) { null })
        assertEquals(1, released)
        assertEquals(listOf(PictureLease.End.FINISHED), ends)
    }

    @Test fun `a timeout leaves the picture alone`() = runTest {
        val out = PictureLease.describe<String>(100, release, onEnd) { awaitCancellation() }
        assertNull(out)
        assertEquals(0, released)
        assertEquals(listOf(PictureLease.End.TIMED_OUT), ends)
    }

    @Test fun `a cancel from outside leaves the picture alone and still cancels`() = runTest {
        val started = CompletableDeferred<Unit>()
        val job = async {
            PictureLease.describe<String>(10_000, release, onEnd) { started.complete(Unit); awaitCancellation() }
        }
        started.await()
        job.cancel()
        var cancelled = false
        try { job.await() } catch (e: CancellationException) { cancelled = true }
        assertTrue(cancelled)
        assertEquals(0, released)
        assertEquals(listOf(PictureLease.End.CANCELLED), ends)
    }

    @Test fun `an ordinary error frees the picture and answers null`() = runTest {
        val out = PictureLease.describe<String>(1_000, release, onEnd) { yield(); error("model failed") }
        assertNull(out)
        assertEquals(1, released)
        assertEquals(listOf(PictureLease.End.FAILED), ends)
    }
}
