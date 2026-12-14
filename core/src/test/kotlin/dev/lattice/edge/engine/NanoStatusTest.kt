package dev.lattice.edge.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** #265: a failed AICore check must not read as a phone that cannot run Gemini Nano. */
class NanoStatusTest {

    @Test fun each_aicore_feature_maps_to_its_own_status() {
        assertEquals(NanoStatus.Available, NanoCheck.of(NanoFeature.AVAILABLE))
        assertEquals(NanoStatus.Downloading, NanoCheck.of(NanoFeature.DOWNLOADING))
        assertEquals(NanoStatus.Downloadable, NanoCheck.of(NanoFeature.DOWNLOADABLE))
        assertEquals(NanoStatus.Unsupported, NanoCheck.of(NanoFeature.UNAVAILABLE))
    }

    @Test fun a_broken_check_carries_its_reason() = runTest {
        // Stands in for a fake AICore client: the check throws instead of answering.
        val status = NanoCheck.probe { throw IllegalStateException("AICore service is busy") }
        assertTrue("a thrown check must not read as AICore's own answer: $status", status is NanoStatus.CheckFailed)
        val reason = (status as NanoStatus.CheckFailed).reason
        assertTrue("the reason must name the exception type: $reason", reason.contains("IllegalStateException"))
        assertTrue("the reason must keep the message: $reason", reason.contains("AICore service is busy"))
    }

    @Test fun a_check_without_a_message_still_names_the_type() = runTest {
        val status = NanoCheck.probe { throw IllegalStateException() } as NanoStatus.CheckFailed
        assertEquals("IllegalStateException", status.reason)
    }

    @Test fun a_long_or_multi_line_message_is_cut_to_one_short_line() = runTest {
        val status = NanoCheck.probe {
            throw RuntimeException("first line\nsecond line " + "x".repeat(500))
        } as NanoStatus.CheckFailed
        assertTrue("reason is ${status.reason.length} chars", status.reason.length <= NanoStatus.MAX_REASON)
        assertFalse("a reason must stay on one line: ${status.reason}", status.reason.contains("\n"))
    }

    @Test fun a_cancelled_check_is_not_a_failure() = runTest {
        try {
            NanoCheck.probe { throw CancellationException("the screen went away") }
            fail("cancellation must be rethrown, not reported as a failed check")
        } catch (e: CancellationException) {
            assertEquals("the screen went away", e.message)
        }
    }

    @Test fun only_aicores_own_answer_says_not_supported() {
        assertEquals("Not supported on this phone", NanoStatusText.line(NanoStatus.Unsupported))

        val failed = NanoStatusText.line(NanoStatus.CheckFailed("IllegalStateException: AICore service is busy"))
        assertNotEquals("Not supported on this phone", failed)
        assertTrue("a failed check must say so: $failed", failed.contains("Check failed"))
        assertTrue(failed.contains("AICore service is busy"))
    }

    @Test fun the_wording_of_every_other_state_stays() {
        assertEquals(NanoStatusText.CHECKING, NanoStatusText.line(NanoStatus.Checking))
        assertEquals("Ready", NanoStatusText.line(NanoStatus.Available))
        assertEquals("Ready to download", NanoStatusText.line(NanoStatus.Downloadable))
        assertEquals("Downloading through AICore", NanoStatusText.line(NanoStatus.Downloading))
    }

    @Test fun a_failed_check_can_be_tried_again_and_a_refusal_cannot() {
        assertTrue(NanoStatusText.retryable(NanoStatus.CheckFailed("busy")))
        assertTrue(NanoStatusText.retryable(NanoStatus.Downloading))
        assertFalse(NanoStatusText.retryable(NanoStatus.Unsupported))
        assertFalse(NanoStatusText.retryable(NanoStatus.Available))
        assertFalse(NanoStatusText.retryable(NanoStatus.Downloadable))
        assertFalse(NanoStatusText.retryable(NanoStatus.Checking))
    }
}
