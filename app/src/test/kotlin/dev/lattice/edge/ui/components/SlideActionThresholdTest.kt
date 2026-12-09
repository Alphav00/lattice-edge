package dev.lattice.edge.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The slide rail confirms only when the thumb is released past [SLIDE_CONFIRM_FRACTION] of its travel.
 * (The tap-vs-accessibility-click behaviour needs Compose UI tests, which this module has no
 * ui-test dependency for; it is covered by the phone check.)
 */
class SlideActionThresholdTest {
    @Test
    fun releaseAtStartDoesNotConfirm() {
        assertFalse(slideReachedConfirm(offsetPx = 0f, maxDragPx = 300f))
    }

    @Test
    fun releaseShortOfThresholdDoesNotConfirm() {
        assertFalse(slideReachedConfirm(offsetPx = 300f * 0.8f, maxDragPx = 300f))
    }

    @Test
    fun releaseAtThresholdConfirms() {
        assertTrue(slideReachedConfirm(offsetPx = 300f * SLIDE_CONFIRM_FRACTION, maxDragPx = 300f))
    }

    @Test
    fun releaseAtEndConfirms() {
        assertTrue(slideReachedConfirm(offsetPx = 300f, maxDragPx = 300f))
    }

    /**
     * Before onSizeChanged the component passes its raw travel, trackWidthPx (0) minus the thumb width,
     * which is negative; a thumb at rest must not confirm. A rail no wider than the thumb has no travel.
     */
    @Test
    fun unmeasuredRailNeverConfirms() {
        val thumbPx = 144f
        val trackWidthPx = 0
        assertFalse(slideReachedConfirm(offsetPx = 0f, maxDragPx = trackWidthPx - thumbPx))
        assertFalse(slideReachedConfirm(offsetPx = 0f, maxDragPx = 0f))
    }
}
