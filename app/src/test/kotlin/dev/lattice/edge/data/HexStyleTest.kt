package dev.lattice.edge.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HexStyleTest {
    @Test fun default_encodes_to_nothing_and_decodes_back() {
        assertEquals("", HexStyle.DEFAULT.encode())
        assertEquals(HexStyle.DEFAULT, HexStyle.decode(""))
        assertEquals(HexStyle.DEFAULT, HexStyle.decode(null))
    }

    @Test fun every_field_round_trips() {
        val s = HexStyle(
            core = 0xFFFFD6C2, edges = 0xFFFF9466, trail = 0x80F0653AL, glow = 0xFFF0C35A,
            spin = 1.5f, trailLength = 64, drift = 0.25f, pulse = 0.75f, corner = 'C', glowKind = HexGlow.NEON,
        )
        assertEquals(s, HexStyle.decode(s.encode()))
    }

    @Test fun bad_values_fall_back_or_clamp_and_never_throw() {
        val s = HexStyle.decode("core=zz,spin=9,len=1000,drift=-3,pulse=NaN,corner=q,glowkind=LASER,junk,=x")
        assertEquals(null, s.core)
        assertEquals(HexStyle.SPIN_MAX, s.spin)
        assertEquals(HexStyle.TRAIL_MAX, s.trailLength)
        assertEquals(0f, s.drift)
        assertEquals(HexStyle.DEFAULT.pulse, s.pulse)
        assertEquals(null, s.corner)
        assertEquals(null, s.glowKind)
    }

    @Test fun lower_case_corner_letter_is_accepted() {
        assertEquals('E', HexStyle.decode("corner=e").corner)
    }

    @Test fun six_digit_colour_is_opaque() {
        assertEquals(0xFF112233, HexStyle.decode("core=112233").core)
    }

    @Test fun map_keeps_one_style_per_theme_and_drops_defaults() {
        val map = mapOf(
            ThemeMode.HELLSCAPE to HexStyle(corner = 'A', glowKind = HexGlow.EMBER),
            ThemeMode.COLD_OCCULT to HexStyle(spin = 0.5f),
            ThemeMode.AERO_2000 to HexStyle.DEFAULT,
        )
        val back = HexStyle.decodeMap(HexStyle.encodeMap(map))
        assertEquals(setOf(ThemeMode.HELLSCAPE, ThemeMode.COLD_OCCULT), back.keys)
        assertEquals(map[ThemeMode.HELLSCAPE], back[ThemeMode.HELLSCAPE])
        assertTrue(HexStyle.decodeMap("NOPE:spin=2;;HELLSCAPE").isEmpty())
    }

    @Test fun paces_are_today_at_the_default() {
        assertEquals(1.0, HexStyle.DEFAULT.driftPace, 1e-9)
        assertEquals(1f, HexStyle.DEFAULT.pulsePace, 1e-6f)
    }
}
