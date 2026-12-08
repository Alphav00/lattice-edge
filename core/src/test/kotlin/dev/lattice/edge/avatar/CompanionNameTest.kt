package dev.lattice.edge.avatar

import org.junit.Assert.assertEquals
import org.junit.Test

class CompanionNameTest {
    @Test fun blank_or_missing_falls_back_to_the_default() {
        for (raw in listOf(null, "", "   ", "\n\t", "\u200E\u202E", "\u200D \u200C")) assertEquals("[$raw]", "Val", CompanionName.normalize(raw))
    }

    @Test fun a_name_is_trimmed_and_inner_spaces_collapse() {
        assertEquals("Clip", CompanionName.normalize("  Clip  "))
        assertEquals("Mx Clip", CompanionName.normalize("Mx \n\t  Clip"))
    }

    @Test fun control_and_bidi_characters_are_dropped() {
        assertEquals("Clippy", CompanionName.normalize("Cli\u0000p‮py\u0007"))
    }

    @Test fun a_long_name_is_cut_to_the_limit() {
        val n = CompanionName.normalize("A".repeat(40))
        assertEquals(CompanionName.MAX_LENGTH, n.length)
        // A cut never leaves half a surrogate pair or a trailing space.
        assertEquals("A".repeat(23), CompanionName.normalize("A".repeat(23) + "😀" + "tail"))
        assertEquals("A".repeat(23), CompanionName.normalize("A".repeat(23) + " " + "BBBBB"))
    }

    @Test fun zero_width_joiners_inside_emoji_are_kept() {
        val coder = "\uD83D\uDC69\u200D\uD83D\uDCBB" // woman technologist: one emoji, held together by a ZWJ
        assertEquals("Ada $coder", CompanionName.normalize("Ada $coder"))
    }

    @Test fun lone_surrogates_and_dangling_joiners_are_dropped() {
        assertEquals("Ab", CompanionName.normalize("A\uD83Db"))
        assertEquals("Ab", CompanionName.normalize("A\uDE00b"))
        // The cut lands right after a joiner: it goes too.
        assertEquals("A".repeat(23), CompanionName.normalize("A".repeat(23) + "\u200D\uD83D\uDCBB"))
    }

    @Test fun ordinary_names_are_kept_as_typed() {
        for (n in listOf("Val", "Clippy", "Zoë", "ヴァル", "R2 😀")) assertEquals(n, CompanionName.normalize(n))
    }

    @Test fun bubble_size_is_clamped_and_snapped() {
        assertEquals(EdgeDock.BUBBLE_DP, EdgeDock.bubbleDp(null))
        assertEquals(60, EdgeDock.bubbleDp(60))
        assertEquals(48, EdgeDock.bubbleDp(10))
        assertEquals(120, EdgeDock.bubbleDp(500))
        assertEquals(64, EdgeDock.bubbleDp(63))
        assertEquals(60, EdgeDock.bubbleDp(61))
        for (v in 0..200) {
            val d = EdgeDock.bubbleDp(v)
            assert(d in EdgeDock.MIN_BUBBLE_DP..EdgeDock.MAX_BUBBLE_DP && (d - EdgeDock.MIN_BUBBLE_DP) % EdgeDock.BUBBLE_STEP_DP == 0) { "$v -> $d" }
        }
    }
}
