package dev.lattice.edge.assist

import android.service.voice.VoiceInteractionSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The assistant panel's own words and the show-flag labels.
 *
 * The panel offers a Settings shortcut only when its status holds [AssistWords.SETTINGS_HINT], so the
 * how-to line must keep that hint inside it (Chi 2026-12-21).
 */
class HexCoreAssistWordsTest {
    @Test fun no_flags_are_named_raw() {
        assertEquals("flags=0", showFlagsLabel(0))
    }

    @Test fun the_assist_bit_is_named() {
        assertEquals("assist", showFlagsLabel(1))
    }

    @Test fun the_screenshot_bit_is_named() {
        assertEquals("screenshot", showFlagsLabel(2))
    }

    @Test fun the_gesture_bit_is_named() {
        assertEquals("gesture", showFlagsLabel(4))
    }

    @Test fun every_known_bit_is_named() {
        assertEquals("assist+screenshot+gesture", showFlagsLabel(7))
    }

    @Test fun each_platform_bit_carries_its_own_name() {
        assertEquals("assist", showFlagsLabel(VoiceInteractionSession.SHOW_WITH_ASSIST))
        assertEquals("screenshot", showFlagsLabel(VoiceInteractionSession.SHOW_WITH_SCREENSHOT))
        assertEquals("gesture", showFlagsLabel(VoiceInteractionSession.SHOW_SOURCE_ASSIST_GESTURE))
        assertEquals("screen content", showFlagsLabel(VoiceInteractionSession.SHOW_WITH_ASSIST_STRUCTURE_SCREEN_CONTENT))
    }

    @Test fun the_how_to_keeps_the_settings_hint() {
        assertTrue(AssistWords.HOW_TO.contains(AssistWords.SETTINGS_HINT))
    }

    @Test fun the_how_to_points_at_the_consolidated_switch() {
        assertTrue(AssistWords.HOW_TO.contains("Use screen and app data"))
        assertTrue(AssistWords.HOW_TO.contains("Digital assistant app"))
    }
}
