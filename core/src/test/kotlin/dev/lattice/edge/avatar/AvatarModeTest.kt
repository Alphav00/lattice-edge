package dev.lattice.edge.avatar

import org.junit.Assert.assertEquals
import org.junit.Test

class AvatarModeTest {
    @Test fun default_is_hexcore_with_phi_name() {
        assertEquals(AvatarMode.HEXCORE, AvatarMode.DEFAULT)
        assertEquals("pHi", CompanionName.HEXCORE_DEFAULT)
        assertEquals("pHi", CompanionName.resolve(null, isHexCore = true))
        assertEquals("pHi", CompanionName.resolve("   ", isHexCore = true))
        assertEquals("Val", CompanionName.resolve(null, isHexCore = false))
        assertEquals("Val", CompanionName.resolve("   ", isHexCore = false))
        assertEquals("Clip", CompanionName.resolve("  Clip  ", isHexCore = true))
    }

    @Test fun from_stored_round_trips_all_modes() {
        assertEquals(AvatarMode.HEXCORE, AvatarMode.fromStored("HEXCORE"))
        assertEquals(AvatarMode.ORB, AvatarMode.fromStored("ORB"))
        assertEquals(AvatarMode.SPRITE, AvatarMode.fromStored("SPRITE"))
        assertEquals(AvatarMode.HEXCORE, AvatarMode.fromStored(null))
        assertEquals(AvatarMode.HEXCORE, AvatarMode.fromStored("UNKNOWN"))
    }
}
