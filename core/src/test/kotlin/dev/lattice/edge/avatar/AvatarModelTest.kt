package dev.lattice.edge.avatar

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarModelTest {
    @Test fun atlas_grid_matches_the_cockpit_workbench_atlas() {
        assertEquals(1152, AtlasGrid.WIDTH)
        assertEquals(2304, AtlasGrid.HEIGHT)
        assertTrue(AtlasGrid.accepts(1152, 2304))
        assertFalse(AtlasGrid.accepts(2304, 1152))
        assertFalse(AtlasGrid.accepts(1152, 2303))
        AvatarPose.entries.forEach { assertTrue(it.name, it.frames in 1..AtlasGrid.COLS) }
    }

    @Test fun rows_follow_the_workbench_order() {
        val expected = listOf(
            AvatarPose.IDLE, AvatarPose.TALK, AvatarPose.WAVE, AvatarPose.TUNING,
            AvatarPose.APPROVED, AvatarPose.ERROR, AvatarPose.STANDBY, AvatarPose.GENERATING,
        )
        expected.forEachIndexed { i, p -> assertEquals(p.name, i, p.row) }
    }

    @Test fun every_pose_has_a_producer() {
        val seen = mutableSetOf<AvatarPose>()
        val signals = listOf(
            AvatarSignal.Appeared, AvatarSignal.Touched, AvatarSignal.Busy, AvatarSignal.Replied(false),
            AvatarSignal.Replied(true), AvatarSignal.Typing, AvatarSignal.Kept,
        )
        signals.forEach { sig -> AvatarMood(0).also { seen += it.on(sig, 1) } }
        // Timeouts: transient -> idle -> standby.
        val m = AvatarMood(0)
        m.on(AvatarSignal.Appeared, 0)
        seen += m.tick(AvatarMood.TRANSIENT_MS)
        seen += m.tick(AvatarMood.TRANSIENT_MS + AvatarMood.STANDBY_MS)
        assertEquals(AvatarPose.entries.toSet(), seen)
    }

    @Test fun typing_tunes_and_keeping_approves_then_both_settle() {
        val m = AvatarMood(0)
        assertEquals(AvatarPose.TUNING, m.on(AvatarSignal.Typing, 0))
        assertEquals(AvatarPose.IDLE, m.tick(AvatarMood.TRANSIENT_MS))
        assertEquals(AvatarPose.APPROVED, m.on(AvatarSignal.Kept, AvatarMood.TRANSIENT_MS + 1))
        assertEquals(AvatarPose.IDLE, m.tick(2 * AvatarMood.TRANSIENT_MS + 1))
    }

    @Test fun nothing_but_a_reply_interrupts_thinking() {
        val m = AvatarMood(0)
        m.on(AvatarSignal.Busy, 0)
        for (s in listOf(AvatarSignal.Appeared, AvatarSignal.Touched, AvatarSignal.Typing, AvatarSignal.Kept)) {
            assertEquals(s.toString(), AvatarPose.GENERATING, m.on(s, 5))
        }
        assertEquals(0, m.poseStartMs)
    }

    @Test fun speaking_talks_and_holds_until_speech_ends() {
        val m = AvatarMood(0)
        assertEquals(AvatarPose.TALK, m.on(AvatarSignal.Speaking(true), 0))
        // Long speech: TALK does not time out while it plays.
        assertEquals(AvatarPose.TALK, m.tick(3 * AvatarMood.TRANSIENT_MS))
        assertEquals(AvatarPose.TALK, m.on(AvatarSignal.Speaking(false), 3 * AvatarMood.TRANSIENT_MS))
        assertEquals(AvatarPose.IDLE, m.tick(3 * AvatarMood.TRANSIENT_MS + 1))
    }

    @Test fun speech_never_breaks_the_thinking_lock() {
        val m = AvatarMood(0)
        m.on(AvatarSignal.Busy, 0)
        assertEquals(AvatarPose.GENERATING, m.on(AvatarSignal.Speaking(true), 5))
        assertEquals(AvatarPose.GENERATING, m.on(AvatarSignal.Speaking(false), 6))
        assertEquals(0, m.poseStartMs)
        assertEquals(AvatarPose.GENERATING, m.tick(10 * AvatarMood.TRANSIENT_MS))
    }

    @Test fun reply_talk_still_times_out_when_nothing_speaks() {
        val m = AvatarMood(0)
        assertEquals(AvatarPose.TALK, m.on(AvatarSignal.Replied(false), 0))
        assertEquals(AvatarPose.TALK, m.tick(AvatarMood.TRANSIENT_MS - 1))
        assertEquals(AvatarPose.IDLE, m.tick(AvatarMood.TRANSIENT_MS))
    }

    @Test fun speech_ending_leaves_other_poses_alone() {
        val m = AvatarMood(0)
        m.on(AvatarSignal.Speaking(true), 0)
        assertEquals(AvatarPose.TUNING, m.on(AvatarSignal.Typing, 10))
        assertEquals(AvatarPose.TUNING, m.on(AvatarSignal.Speaking(false), 20))
    }

    @Test fun a_short_pose_during_speech_returns_to_talk() {
        val m = AvatarMood(0)
        m.on(AvatarSignal.Speaking(true), 0)
        assertEquals(AvatarPose.APPROVED, m.on(AvatarSignal.Kept, 10))
        assertEquals(AvatarPose.APPROVED, m.tick(10 + AvatarMood.TRANSIENT_MS - 1))
        // Still speaking: back to TALK, and it holds.
        assertEquals(AvatarPose.TALK, m.tick(10 + AvatarMood.TRANSIENT_MS))
        assertEquals(AvatarPose.TALK, m.tick(10 + 5 * AvatarMood.TRANSIENT_MS))
        // Speech over: TALK times out as usual.
        val end = 10 + 5 * AvatarMood.TRANSIENT_MS
        m.on(AvatarSignal.Speaking(false), end)
        assertEquals(AvatarPose.IDLE, m.tick(end + AvatarMood.TRANSIENT_MS))
    }

    @Test fun a_short_pose_after_speech_falls_back_to_idle() {
        val m = AvatarMood(0)
        m.on(AvatarSignal.Speaking(true), 0)
        m.on(AvatarSignal.Touched, 10)
        m.on(AvatarSignal.Speaking(false), 20)
        assertEquals(AvatarPose.IDLE, m.tick(10 + AvatarMood.TRANSIENT_MS))
    }

    @Test fun frames_advance_at_the_pose_rate_and_wrap() {
        val p = AvatarPose.GENERATING // 6 frames at 10 fps
        assertEquals(0, p.frameAt(0))
        assertEquals(0, p.frameAt(99))
        assertEquals(1, p.frameAt(100))
        assertEquals(5, p.frameAt(599))
        assertEquals(0, p.frameAt(600))
        assertEquals(0, p.frameAt(-50))
    }

    @Test fun reduced_motion_pins_the_first_frame() {
        assertEquals(0, AvatarPose.TALK.frameAt(12_345, reducedMotion = true))
    }

    @Test fun portrait_crop_is_inside_its_cell_and_clamps_the_frame() {
        assertArrayEquals(intArrayOf(22, 14, 148), AtlasGrid.portrait(AvatarPose.IDLE, 0))
        assertArrayEquals(intArrayOf(3 * 192 + 22, 7 * 288 + 14, 148), AtlasGrid.portrait(AvatarPose.GENERATING, 3))
        // ERROR has 2 frames; frame 9 clamps to 1.
        assertArrayEquals(intArrayOf(192 + 22, 5 * 288 + 14, 148), AtlasGrid.portrait(AvatarPose.ERROR, 9))
        AvatarPose.entries.forEach { p ->
            val (x, y, s) = AtlasGrid.portrait(p, p.frames - 1).toList()
            assertTrue(x + s <= AtlasGrid.WIDTH && y + s <= AtlasGrid.HEIGHT)
        }
    }

    @Test fun appearing_waves_then_settles_to_idle_then_standby() {
        val m = AvatarMood(0)
        assertEquals(AvatarPose.WAVE, m.on(AvatarSignal.Appeared, 0))
        assertEquals(AvatarPose.WAVE, m.tick(AvatarMood.TRANSIENT_MS - 1))
        assertEquals(AvatarPose.IDLE, m.tick(AvatarMood.TRANSIENT_MS))
        assertEquals(AvatarPose.IDLE, m.tick(AvatarMood.STANDBY_MS - 1))
        assertEquals(AvatarPose.STANDBY, m.tick(AvatarMood.STANDBY_MS))
        assertEquals(AvatarMood.STANDBY_MS, m.poseStartMs)
    }

    @Test fun busy_never_times_out_until_a_reply() {
        val m = AvatarMood(0)
        m.on(AvatarSignal.Busy, 10)
        assertEquals(AvatarPose.GENERATING, m.tick(10 + 10 * AvatarMood.STANDBY_MS))
        assertEquals(AvatarPose.TALK, m.on(AvatarSignal.Replied(failed = false), 20))
        assertEquals(AvatarPose.IDLE, m.tick(20 + AvatarMood.TRANSIENT_MS))
    }

    @Test fun failed_reply_shows_error_and_touch_does_not_interrupt_thinking() {
        val m = AvatarMood(0)
        m.on(AvatarSignal.Busy, 0)
        assertEquals(AvatarPose.GENERATING, m.on(AvatarSignal.Touched, 5))
        assertEquals(AvatarPose.ERROR, m.on(AvatarSignal.Replied(failed = true), 6))
        assertEquals(AvatarPose.WAVE, m.on(AvatarSignal.Touched, 7))
    }

    @Test fun touch_wakes_standby() {
        val m = AvatarMood(0)
        m.tick(AvatarMood.STANDBY_MS)
        assertEquals(AvatarPose.STANDBY, m.pose)
        assertEquals(AvatarPose.WAVE, m.on(AvatarSignal.Touched, AvatarMood.STANDBY_MS + 1))
    }

    @Test fun same_pose_keeps_its_start_time() {
        val m = AvatarMood(0)
        m.on(AvatarSignal.Busy, 100)
        m.on(AvatarSignal.Busy, 900)
        assertEquals(100, m.poseStartMs)
    }

    @Test fun edge_snap_picks_the_nearest_side() {
        assertEquals(DockEdge.LEFT, EdgeDock.snap(100, 1080))
        assertEquals(DockEdge.LEFT, EdgeDock.snap(539, 1080))
        assertEquals(DockEdge.RIGHT, EdgeDock.snap(540, 1080))
        assertEquals(DockEdge.RIGHT, EdgeDock.snap(1079, 1080))
    }

    @Test fun docked_x_keeps_the_margin() {
        assertEquals(16, EdgeDock.dockedX(DockEdge.LEFT, 1080, 158, 16))
        assertEquals(1080 - 158 - 16, EdgeDock.dockedX(DockEdge.RIGHT, 1080, 158, 16))
        assertEquals(16, EdgeDock.dockedX(DockEdge.RIGHT, 100, 158, 16))
    }

    @Test fun clamp_y_respects_insets() {
        assertEquals(80, EdgeDock.clampY(-40, 2400, 158, 80, 120))
        assertEquals(2400 - 120 - 158, EdgeDock.clampY(9_999, 2400, 158, 80, 120))
        assertEquals(1000, EdgeDock.clampY(1000, 2400, 158, 80, 120))
        assertEquals(80, EdgeDock.clampY(50, 200, 158, 80, 120))
    }

    @Test fun y_fraction_round_trips_and_rejects_bad_values() {
        val y = 900
        val f = EdgeDock.toFraction(y, 2400, 158)
        assertEquals(y, EdgeDock.fromFraction(f, 2400, 158), )
        assertEquals((0.38f * (2400 - 158)).toInt(), EdgeDock.fromFraction(Float.NaN, 2400, 158))
        assertEquals(2400 - 158, EdgeDock.fromFraction(7f, 2400, 158))
        assertEquals(0, EdgeDock.fromFraction(-1f, 2400, 158))
    }

    @Test fun stored_edge_defaults_right() {
        assertEquals(DockEdge.LEFT, DockEdge.fromStored("LEFT"))
        assertEquals(DockEdge.RIGHT, DockEdge.fromStored(null))
        assertEquals(DockEdge.RIGHT, DockEdge.fromStored("left"))
    }

    @Test fun drag_gate_stays_a_tap_within_slop() {
        val g = DragGate(slopPx = 20f)
        g.down(100f, 100f)
        assertFalse(g.move(110f, 110f)) // 14.1 px
        assertFalse(g.move(100f, 120f)) // exactly 20 px is still a tap
        assertFalse(g.dragging)
        assertTrue(g.move(100f, 121f))
        assertTrue(g.move(100f, 100f)) // once dragging, stays dragging
        assertEquals(-30, g.offsetX(70f))
        assertEquals(15, g.offsetY(115f))
        g.down(0f, 0f)
        assertFalse(g.dragging)
    }

    @Test fun frame_clock_stops_with_the_screen_and_slows_for_battery_saver() {
        assertEquals(null, FrameClock.intervalMs(AvatarPose.GENERATING, screenOn = false, powerSave = false, reducedMotion = false))
        assertEquals(100L, FrameClock.intervalMs(AvatarPose.GENERATING, screenOn = true, powerSave = false, reducedMotion = false))
        assertEquals(FrameClock.SLOW_MS, FrameClock.intervalMs(AvatarPose.GENERATING, screenOn = true, powerSave = true, reducedMotion = false))
        assertEquals(FrameClock.SLOW_MS, FrameClock.intervalMs(AvatarPose.IDLE, screenOn = true, powerSave = false, reducedMotion = true))
        assertTrue(FrameClock.animates(powerSave = false, reducedMotion = false))
        assertFalse(FrameClock.animates(powerSave = true, reducedMotion = false))
        AvatarPose.entries.forEach { p ->
            val ms = FrameClock.intervalMs(p, true, false, false)!!
            assertTrue(p.name, ms in 100L..FrameClock.SLOW_MS)
        }
    }

    @Test fun panel_cap_is_sixty_percent() {
        assertEquals(1440, EdgeDock.panelMaxHeight(2400))
        assertEquals(0, EdgeDock.panelMaxHeight(-5))
    }

    @Test fun guard_hides_for_calls_password_fields_and_full_screen_in_that_order() {
        assertEquals(null, OverlayGuard.hideReason(inCall = false, passwordField = false, fullScreen = false))
        assertEquals(HideReason.CALL, OverlayGuard.hideReason(inCall = true, passwordField = true, fullScreen = true))
        assertEquals(HideReason.PASSWORD_FIELD, OverlayGuard.hideReason(inCall = false, passwordField = true, fullScreen = true))
        assertEquals(HideReason.FULL_SCREEN, OverlayGuard.hideReason(inCall = false, passwordField = false, fullScreen = true))
    }

    @Test fun dismissed_goes_quiet_to_idle_never_to_error() {
        for (from in listOf(AvatarSignal.Replied(false), AvatarSignal.Kept, AvatarSignal.Touched, AvatarSignal.Typing)) {
            val m = AvatarMood(0)
            m.on(from, 10)
            assertEquals(AvatarPose.IDLE, m.on(AvatarSignal.Dismissed, 20))
        }
    }

    @Test fun dismissed_during_speech_returns_to_talk_not_idle() {
        val m = AvatarMood(0)
        m.on(AvatarSignal.Speaking(true), 5)
        assertEquals(AvatarPose.TALK, m.on(AvatarSignal.Dismissed, 20))
        m.on(AvatarSignal.Speaking(false), 30)
        assertEquals(AvatarPose.IDLE, m.on(AvatarSignal.Dismissed, 40))
    }

    @Test fun pin_approves_then_settles_and_returns_to_talk_during_speech() {
        val m = AvatarMood(0)
        assertEquals(AvatarPose.APPROVED, m.on(AvatarSignal.PinSkill, 100))
        assertEquals(AvatarPose.APPROVED, m.tick(100 + AvatarMood.TRANSIENT_MS - 1))
        assertEquals(AvatarPose.IDLE, m.tick(100 + AvatarMood.TRANSIENT_MS))
        val s = AvatarMood(0)
        s.on(AvatarSignal.Speaking(true), 10)
        s.on(AvatarSignal.PinSkill, 20)
        assertEquals(AvatarPose.TALK, s.tick(20 + AvatarMood.TRANSIENT_MS))
    }

    @Test fun retry_tunes_then_busy_thinks() {
        val m = AvatarMood(0)
        m.on(AvatarSignal.Replied(false), 10)
        assertEquals(AvatarPose.TUNING, m.on(AvatarSignal.Retried, 20))
        assertEquals(AvatarPose.GENERATING, m.on(AvatarSignal.Busy, 21))
    }

    @Test fun the_new_signals_never_break_the_thinking_lock() {
        for (sig in listOf(AvatarSignal.Dismissed, AvatarSignal.Retried, AvatarSignal.PinSkill)) {
            val m = AvatarMood(0)
            m.on(AvatarSignal.Busy, 10)
            assertEquals(AvatarPose.GENERATING, m.on(sig, 50))
            assertEquals(10L, m.poseStartMs)
            assertEquals(AvatarPose.IDLE, m.previousPose)
        }
    }

    @Test fun previous_pose_updates_only_on_a_real_change() {
        val m = AvatarMood(5)
        assertEquals(null, m.previousPose)
        m.on(AvatarSignal.Touched, 100)
        assertEquals(AvatarPose.IDLE, m.previousPose)
        assertEquals(5L, m.previousPoseStartMs)
        m.on(AvatarSignal.Touched, 200)
        assertEquals(AvatarPose.IDLE, m.previousPose)
        assertEquals(100L, m.poseStartMs)
        m.on(AvatarSignal.Typing, 300)
        assertEquals(AvatarPose.WAVE, m.previousPose)
        assertEquals(100L, m.previousPoseStartMs)
        assertEquals(300L, m.poseStartMs)
    }

    @Test fun feedback_ledger_records_signals_without_raw_text() {
        val ledger = AvatarFeedbackLedger()
        val rawPrompt = "Secret user prompt text"
        val rawAnswer = "Secret assistant reply text"

        val kept = ledger.record(AvatarSignal.Kept, atMs = 10L, macroName = "SUMMARIZE", answerChars = rawAnswer.length)
        val dismissed = ledger.record(AvatarSignal.Dismissed, atMs = 20L, macroName = "REWRITE", answerChars = rawAnswer.length)
        val retried = ledger.record(AvatarSignal.Retried, atMs = 30L, macroName = "EXPLAIN", answerIsError = true)
        val pinned = ledger.record(AvatarSignal.PinSkill, atMs = 40L, macroName = "TRANSLATE")

        assertEquals(AvatarFeedbackEvent.Kind.KEPT, kept?.kind)
        assertEquals(AvatarFeedbackLedger.REWARD_KEPT, kept?.reward)
        assertEquals(AvatarFeedbackEvent.Kind.DISMISSED, dismissed?.kind)
        assertEquals(AvatarFeedbackLedger.REWARD_DISMISSED, dismissed?.reward)
        assertEquals(AvatarFeedbackEvent.Kind.RETRIED, retried?.kind)
        assertEquals(AvatarFeedbackLedger.REWARD_RETRIED, retried?.reward)
        assertEquals(AvatarFeedbackEvent.Kind.PIN_SKILL, pinned?.kind)
        assertEquals(AvatarFeedbackLedger.REWARD_PIN_SKILL, pinned?.reward)

        assertEquals(4, ledger.events.size)
        assertTrue(ledger.events.isNotEmpty())
        ledger.events.forEach { ev ->
            val summary = ev.logSummary()
            assertFalse(summary.contains(rawPrompt))
            assertFalse(summary.contains(rawAnswer))
        }
    }
}
