package dev.lattice.edge.avatar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HexCoreStateTest {
    @Test fun exactly_five_modes_with_unique_shader_ids() {
        assertEquals(5, HexCoreState.entries.size)
        assertEquals(listOf(0, 1, 2, 3, 4), HexCoreState.entries.map { it.shaderModeId })
    }

    @Test fun bloom_never_exceeds_cap_and_budget_under_120hz() {
        assertEquals(0.26f, HexCoreState.BLOOM_CAP, 0.0001f)
        assertTrue(HexCoreState.FRAME_BUDGET_MS <= 8.3f)
        HexCoreState.entries.forEach { state ->
            assertTrue("${state.name} bloom exceeds cap", state.bloomIntensity in 0f..HexCoreState.BLOOM_CAP)
        }
    }

    @Test fun all_avatar_poses_map_cleanly_to_five_states() {
        assertEquals(HexCoreState.STANDBY, HexCoreState.fromPose(AvatarPose.IDLE))
        assertEquals(HexCoreState.STANDBY, HexCoreState.fromPose(AvatarPose.STANDBY))
        assertEquals(HexCoreState.WAVE, HexCoreState.fromPose(AvatarPose.WAVE))
        assertEquals(HexCoreState.WAVE, HexCoreState.fromPose(AvatarPose.TUNING))
        assertEquals(HexCoreState.GENERATING, HexCoreState.fromPose(AvatarPose.GENERATING))
        assertEquals(HexCoreState.APPROVED, HexCoreState.fromPose(AvatarPose.APPROVED))
        assertEquals(HexCoreState.APPROVED, HexCoreState.fromPose(AvatarPose.TALK))
        assertEquals(HexCoreState.ERROR, HexCoreState.fromPose(AvatarPose.ERROR))
    }
}
