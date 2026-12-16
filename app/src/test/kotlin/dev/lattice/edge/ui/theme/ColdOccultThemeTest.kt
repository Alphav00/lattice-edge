package dev.lattice.edge.ui.theme

import dev.lattice.edge.data.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * WCAG 2.2 AA checks for the Cold Occult token pairs (docs/design-tokens.json, semantic mode
 * `cold-occult`): body text >= 4.5:1, tappable control outlines >= 3:1, and the selected-chip
 * gold-on-wine and primary-action ink pairs >= 4.5:1.
 */
class ColdOccultThemeTest {
    private fun channel(v: Int): Double {
        val c = v / 255.0
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun lum(hex: Long): Double {
        val r = ((hex shr 16) and 0xFF).toInt()
        val g = ((hex shr 8) and 0xFF).toInt()
        val b = (hex and 0xFF).toInt()
        return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)
    }

    private fun contrast(a: Long, b: Long): Double {
        val la = lum(a)
        val lb = lum(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun assertAtLeast(name: String, fg: Long, bg: Long, minimum: Double) {
        val ratio = contrast(fg, bg)
        assertTrue("$name contrast $ratio < $minimum", ratio >= minimum)
    }

    // Cold Occult primitives (mirror docs/design-tokens.json).
    private val void = 0x07090EL
    private val page = 0x0A0C10L
    private val panel = 0x0E1523L
    private val panelBottom = 0x0B1019L
    private val raised = 0x151C2AL
    private val hairline = 0x1E293BL
    private val outline = 0x64748BL
    private val frost = 0xE2E8F0L
    private val mist = 0x94A3B8L
    private val ember = 0xF97316L
    private val emberHot = 0xDB371FL
    private val gold = 0xFBBF24L
    private val goldPale = 0xFDE68AL
    private val wine = 0x451628L
    private val neon = 0xEC4899L
    private val local = 0x10B981L
    private val remote = 0x38BDF8L
    private val caution = 0xF59E0BL
    private val fault = 0xFB7185L

    @Test fun bodyTextMeetsFourPointFiveOnAllShellSurfaces() {
        for (surface in listOf(page, panel, panelBottom, raised, void)) {
            assertAtLeast("frost on surface", frost, surface, 4.5)
            assertAtLeast("mist on surface", mist, surface, 4.5)
        }
    }

    @Test fun tappableControlOutlinesMeetThreeToOne() {
        assertAtLeast("control outline on page", outline, page, 3.0)
        assertAtLeast("control outline on panel", outline, panel, 3.0)
        assertAtLeast("control outline on raised", outline, raised, 3.0)
        assertAtLeast("selected ember edge on wine", ember, wine, 3.0)
        assertAtLeast("selected ember edge on panel", ember, panel, 3.0)
    }

    @Test fun signalTextAndDotsMeetContrast() {
        for (signal in listOf(local, remote, caution, fault, neon, ember, gold)) {
            assertAtLeast("signal on page", signal, page, 3.0)
        }
        for (signal in listOf(local, remote, caution, fault)) {
            assertAtLeast("signal text on page", signal, page, 4.5)
            assertAtLeast("signal text on panel", signal, panel, 4.5)
        }
    }

    @Test fun selectedChipAndPrimaryActionInkMeetFourPointFive() {
        assertAtLeast("pale gold on deep wine", goldPale, wine, 4.5)
        assertAtLeast("pale gold on raised", goldPale, raised, 4.5)
        assertAtLeast("ink on ember", page, ember, 4.5)
        // ember-hot is the 1dp action edge, never the text bed; it still clears 3:1 for UI edges.
        assertAtLeast("ember-hot edge on page", emberHot, page, 3.0)
        assertAtLeast("ink on gold", page, gold, 4.5)
        assertAtLeast("ink on neon", page, neon, 4.5)
    }

    @Test fun hairlineIsDecorativeAndNeverTheOnlyControlBoundary() {
        // The hairline is quiet by design; the outline token carries the 3:1 control boundary.
        assertTrue(contrast(hairline, page) < 3.0)
        assertTrue(contrast(outline, page) >= 3.0)
    }

    @Test fun themeModePersistsAndCanonicalisesColdOccult() {
        assertEquals(ThemeMode.COLD_OCCULT, ThemeMode.COLD_OCCULT.canonical())
        assertEquals(ThemeMode.COLD_OCCULT, ThemeMode.fromStored("COLD_OCCULT"))
        assertEquals(ThemeMode.HELLSCAPE, ThemeMode.fromStored("HELLSCAPE"))
        assertEquals(ThemeMode.AERO_2000, ThemeMode.fromStored("AERO_2000"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStored("UNKNOWN"))
    }
}
