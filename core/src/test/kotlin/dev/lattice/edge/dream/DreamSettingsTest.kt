package dev.lattice.edge.dream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DreamSettingsTest {
    private val day = DreamSchedule.DAY_MILLIS

    @Test fun defaults_match_the_design() {
        val s = DreamSettings()
        assertEquals(DreamMode.OFF, s.mode)
        assertEquals(10, s.maxProposals)
        assertEquals(5, s.maxPasses)
        assertEquals(10, s.maxMinutes)
        assertEquals(30, s.journalDays)
        assertEquals(DreamSettings.DEFAULT_PROMPT, s.effectivePrompt)
    }

    @Test fun round_trip_and_clamping() {
        val s = DreamSettings(mode = DreamMode.NIGHTLY, journalDays = 400, maxProposals = 0, prompt = "p")
        val back = DreamSettings.decode(s.encode())
        assertEquals(DreamMode.NIGHTLY, back.mode)
        assertEquals(90, back.journalDays)
        assertEquals(1, back.maxProposals)
        assertEquals("p", back.prompt)
        assertEquals(7, DreamSettings(journalDays = 1).clamped().journalDays)
    }

    @Test fun a_bad_stored_value_reads_as_defaults() {
        assertEquals(DreamSettings(), DreamSettings.decode("{not json"))
        assertEquals(DreamSettings(), DreamSettings.decode(null))
    }

    @Test fun missed_nights_count_from_the_later_of_switch_on_and_last_completed_run() {
        assertEquals(0, DreamSchedule.missedNights(0L, null, 10 * day))
        assertEquals(2, DreamSchedule.missedNights(day, null, 3 * day + 5))
        assertEquals(1, DreamSchedule.missedNights(day, 5 * day, 6 * day + 1))
    }

    @Test fun dream_now_shows_after_three_missed_nights_while_nightly() {
        val s = DreamSettings(mode = DreamMode.NIGHTLY, nightlySince = day)
        assertFalse(DreamSchedule.showDreamNow(s, null, 3 * day))
        assertTrue(DreamSchedule.showDreamNow(s, null, 4 * day))
        assertFalse(DreamSchedule.showDreamNow(s.copy(mode = DreamMode.MANUAL), null, 10 * day))
    }

    @Test fun delay_to_three_in_the_morning() {
        val hour = 60L * 60 * 1000
        assertEquals(3 * hour, DreamSchedule.delayToNight(0L, 0L))
        assertEquals(day - hour, DreamSchedule.delayToNight(4 * hour, 0L))
        // UTC+2 at 00:00 UTC is 02:00 local: one hour to go.
        assertEquals(hour, DreamSchedule.delayToNight(0L, 2 * hour))
    }
}
