package dev.lattice.edge.avatar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CompanionSoundsTest {

    @Test fun defaultSwitchIsOff() {
        assertFalse(CompanionSounds.DEFAULT_ENABLED)
    }

    @Test fun poseToSoundTableMatchesSpec() {
        assertEquals(CompanionSound.WAVE, CompanionSounds.forPose(AvatarPose.WAVE))
        assertEquals(CompanionSound.GENERATING, CompanionSounds.forPose(AvatarPose.GENERATING))
        assertEquals(CompanionSound.APPROVED, CompanionSounds.forPose(AvatarPose.APPROVED))
        assertEquals(CompanionSound.ERROR, CompanionSounds.forPose(AvatarPose.ERROR))
        assertEquals(CompanionSound.STANDBY, CompanionSounds.forPose(AvatarPose.STANDBY))

        assertNull(CompanionSounds.forPose(AvatarPose.IDLE))
        assertNull(CompanionSounds.forPose(AvatarPose.TALK))
        assertNull(CompanionSounds.forPose(AvatarPose.TUNING))

        val mapped = AvatarPose.entries.mapNotNull { CompanionSounds.forPose(it) }
        assertEquals(5, mapped.size)
        assertEquals(5, mapped.toSet().size)
    }

    @Test fun onPoseChangeSilentWhenSamePose() {
        for (pose in AvatarPose.entries) {
            assertNull(CompanionSounds.onPoseChange(pose, pose))
        }
        assertEquals(CompanionSound.WAVE, CompanionSounds.onPoseChange(AvatarPose.IDLE, AvatarPose.WAVE))
        assertEquals(CompanionSound.STANDBY, CompanionSounds.onPoseChange(AvatarPose.IDLE, AvatarPose.STANDBY))
        assertNull(CompanionSounds.onPoseChange(AvatarPose.WAVE, AvatarPose.IDLE))
        assertNull(CompanionSounds.onPoseChange(AvatarPose.GENERATING, AvatarPose.TALK))
    }

    @Test fun canPlayRequiresEverySilenceRuleToPass() {
        assertTrue(
            CompanionSounds.canPlay(
                enabled = true,
                ringerNormal = true,
                dndOn = false,
                inCall = false,
                overlayShowing = true,
                overlayHidden = false,
                powerSave = false,
                speechPlaying = false,
                micListening = false,
            ),
        )
        assertFalse(canPlayWith(enabled = false))
        assertFalse(canPlayWith(ringerNormal = false))
        assertFalse(canPlayWith(dndOn = true))
        assertFalse(canPlayWith(inCall = true))
        assertFalse(canPlayWith(overlayShowing = false))
        assertFalse(canPlayWith(overlayHidden = true))
        assertFalse(canPlayWith(powerSave = true))
        assertFalse(canPlayWith(speechPlaying = true))
        assertFalse(canPlayWith(micListening = true))
    }

    @Test fun synthesisedEarconsRespectDurationAmplitudeAndDistinctness() {
        val preloaded = CompanionSounds.preloadAll()
        assertEquals(CompanionSound.entries.size, preloaded.size)

        for (sound in CompanionSound.entries) {
            val dur = CompanionSounds.durationMs(sound)
            assertTrue("$sound duration $dur ms exceeds max", dur in 1..CompanionSounds.MAX_DURATION_MS)
            val pcm = preloaded.getValue(sound)
            assertTrue("$sound pcm is empty", pcm.isNotEmpty())
            assertEquals("$sound pcm must be 16-bit aligned", 0, pcm.size % 2)

            val expectedBytes = dur * CompanionSounds.SAMPLE_RATE_HZ / 1_000 * 2
            assertEquals(expectedBytes, pcm.size)

            val samples = ShortArray(pcm.size / 2) { i ->
                ((pcm[i * 2].toInt() and 0xFF) or (pcm[i * 2 + 1].toInt() shl 8)).toShort()
            }
            val peak = samples.maxOf { abs(it.toInt()) }
            assertTrue("$sound has zero energy", peak > 500)
            val maxAllowed = (CompanionSounds.PEAK_AMPLITUDE * 32_767f).toInt() + 2
            assertTrue("$sound peak $peak exceeds quiet cap $maxAllowed", peak <= maxAllowed)
            assertTrue("$sound start not near zero", abs(samples.first().toInt()) < 50)
            assertTrue("$sound end not near zero", abs(samples.last().toInt()) < 50)
        }

        val entries = CompanionSound.entries
        for (i in entries.indices) {
            for (j in i + 1 until entries.size) {
                val a = preloaded.getValue(entries[i])
                val b = preloaded.getValue(entries[j])
                assertNotNull(a)
                assertFalse("${entries[i]} and ${entries[j]} must differ", a.contentEquals(b))
            }
        }
    }

    private fun canPlayWith(
        enabled: Boolean = true,
        ringerNormal: Boolean = true,
        dndOn: Boolean = false,
        inCall: Boolean = false,
        overlayShowing: Boolean = true,
        overlayHidden: Boolean = false,
        powerSave: Boolean = false,
        speechPlaying: Boolean = false,
        micListening: Boolean = false,
    ): Boolean = CompanionSounds.canPlay(
        enabled = enabled,
        ringerNormal = ringerNormal,
        dndOn = dndOn,
        inCall = inCall,
        overlayShowing = overlayShowing,
        overlayHidden = overlayHidden,
        powerSave = powerSave,
        speechPlaying = speechPlaying,
        micListening = micListening,
    )
}
