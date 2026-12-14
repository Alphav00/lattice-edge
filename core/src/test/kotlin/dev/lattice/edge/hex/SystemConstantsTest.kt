package dev.lattice.edge.hex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemConstantsTest {
    @Test fun everyCoreConstantMatchesTheBaseline() {
        val checks = SystemConstants.check(SystemConstants.core())
        val off = checks.filter { it.status != ConstantStatus.MATCH }
        assertTrue("Left the Hex baseline (change HexBaseline.VALUES and docs/HEX_CONSTANTS.md in the same pull request): " +
            off.joinToString { "${it.constant.id}=${it.constant.value}, baseline ${it.baseline}" }, off.isEmpty())
    }

    @Test fun idsAreUniqueAndTheBaselineHasNoOrphans() {
        val ids = SystemConstants.core().map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue("core and app ids overlap", ids.none { it in HexBaseline.APP_IDS })
        assertEquals("every baseline row is owned by a core constant or declared as an app one",
            HexBaseline.VALUES.keys, ids.toSet() + HexBaseline.APP_IDS)
    }

    @Test fun aChangedCapIsDrift() {
        val c = SystemConstant("keyboard.rewrite_cap", "Keyboard rewrite cap", 9_000, "characters", ConstantKind.FIXED)
        val check = SystemConstants.check(listOf(c)).single()
        assertEquals(ConstantStatus.DRIFT, check.status)
        assertEquals("9,000 characters", check.valueText)
        assertEquals("Differs from the baseline of 8,000 characters", check.stateText)
        assertFalse(SystemConstants.holds(listOf(check)))
        assertEquals("1 constant, 1 differs from the baseline", SystemConstants.summary(listOf(check)))
    }

    @Test fun aUserSettingIsCustomNotDrift() {
        val c = SystemConstant("fallback.wait", "Fallback wait", 20, "s", ConstantKind.DEFAULT, current = 45)
        val check = SystemConstants.check(listOf(c)).single()
        assertEquals(ConstantStatus.CUSTOM, check.status)
        assertEquals("45 s", check.valueText)
        assertEquals("Your setting. The default is 20 s", check.stateText)
        assertTrue(SystemConstants.holds(listOf(check)))
    }

    @Test fun aUserValueOnAFixedCapIsIgnoredAndADriftedDefaultStaysDrift() {
        val fixed = SystemConstant("overlay.tick", "Companion frame tick", 33, "ms", ConstantKind.FIXED, current = 16)
        assertEquals(ConstantStatus.MATCH, SystemConstants.check(listOf(fixed)).single().status)
        val moved = SystemConstant("fallback.wait", "Fallback wait", 60, "s", ConstantKind.DEFAULT, current = 60)
        assertEquals(ConstantStatus.DRIFT, SystemConstants.check(listOf(moved)).single().status)
    }

    @Test fun anIdTheBaselineDoesNotKnowIsUnlisted() {
        val c = SystemConstant("new.cap", "New cap", 1, "items", ConstantKind.FIXED)
        val check = SystemConstants.check(listOf(c)).single()
        assertEquals(ConstantStatus.UNLISTED, check.status)
        assertEquals("Not in the baseline", check.stateText)
        assertFalse(SystemConstants.holds(listOf(check)))
    }

    @Test fun theBubbleSizeTheUserChoseShowsAsCustom() {
        val check = SystemConstants.check(SystemConstants.core(bubbleDp = 100)).single { it.constant.id == "overlay.bubble" }
        assertEquals(ConstantStatus.CUSTOM, check.status)
        assertEquals("100 dp", check.valueText)
    }

    @Test fun companionSoundsEnabledShowsAsCustom() {
        val check = SystemConstants.check(SystemConstants.core(companionSounds = true)).single { it.constant.id == "overlay.sounds" }
        assertEquals(ConstantStatus.CUSTOM, check.status)
        assertEquals("1 flag (0 off, 1 on)", check.valueText)
    }

    @Test fun numbersAreGroupedTheSameInEveryLocale() {
        assertEquals("0 ms", HexBaseline.format(0, "ms"))
        assertEquals("512 tokens", HexBaseline.format(512, "tokens"))
        assertEquals("32,000 tokens", HexBaseline.format(32_000, "tokens"))
        assertEquals("1,234,567 items", HexBaseline.format(1_234_567, "items"))
        assertEquals("-1,000 items", HexBaseline.format(-1_000, "items"))
    }

    @Test fun theSummaryCountsAllMatching() {
        val checks = SystemConstants.check(SystemConstants.core())
        assertEquals("${checks.size} constants, all match the baseline", SystemConstants.summary(checks))
        assertTrue(SystemConstants.holds(checks))
    }
}
