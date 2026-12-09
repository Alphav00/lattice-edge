package dev.lattice.edge.horus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HorusTelemetryTest {
    private val golden = JdkEd25519.TestSigner()
    private val pins = listOf(JdkEd25519.TestSigner().publicKeyB64u, golden.publicKeyB64u) // K1 unrelated, K2 signs

    private fun chart(seq: Int, exp: Long, light: String = "GpFl3W") =
        """{"v":"h3","character":{"light":"$light","period_s":120},"gate":{"seq":$seq,"exp":$exp}}""".encodeToByteArray()

    private fun grade(alias: ByteArray, epoch: ByteArray? = alias, sig: String? = HorusTrust.b64u(golden.sign(alias)), now: Long = 1_000) =
        HorusTelemetry.grade(alias, epoch, sig, now, JdkEd25519, latencyMs = 42, pubkeys = pins)

    @Test fun freshWhenSignedByEitherGoldenKeyAndBeforeExp() {
        val r = grade(chart(7, 2_000))
        assertEquals(BeaconState.FRESH, r.state)
        assertEquals(7, r.seq)
        assertEquals(1_000L, r.secondsLeft)
        assertEquals(12, r.chartSha12!!.length)
    }

    @Test fun staleExactlyAtExp() {
        assertEquals(BeaconState.STALE, grade(chart(7, 1_000)).state)
    }

    @Test fun dangerLightIsNotFresh() {
        assertEquals(BeaconState.DANGER, grade(chart(7, 2_000, "FR")).state)
    }

    @Test fun signatureByUnpinnedKeyIsUnverified() {
        val c = chart(7, 2_000)
        val rogue = JdkEd25519.TestSigner()
        assertEquals(BeaconState.UNVERIFIED, grade(c, sig = HorusTrust.b64u(rogue.sign(c))).state)
    }

    @Test fun epochBytesThatDifferFromAliasAreUnverified() {
        val c = chart(7, 2_000)
        val other = chart(7, 2_001)
        assertEquals(BeaconState.UNVERIFIED, grade(c, epoch = other, sig = HorusTrust.b64u(golden.sign(other))).state)
    }

    @Test fun missingSigAndGarbageAreHandled() {
        assertEquals(BeaconState.UNVERIFIED, grade(chart(7, 2_000), sig = null).state)
        assertEquals(BeaconState.UNVERIFIED, grade(chart(7, 2_000), sig = "!!notbase64").state)
        assertEquals(BeaconState.UNREACHABLE, grade("<html>".encodeToByteArray()).state)
        assertEquals(BeaconState.UNREACHABLE, grade(chart(0, 2_000)).state)
    }

    @Test fun sightingFromReadingIsOkOnlyWhenFresh() {
        assertTrue(grade(chart(7, 2_000)).toSighting("pixel10")!!.ok)
        assertEquals(false, grade(chart(7, 900)).toSighting("pixel10")!!.ok)
        assertNull(BeaconReading(BeaconState.UNREACHABLE).toSighting("pixel10"))
    }

    @Test fun pinnedGoldenKeysDecodeTo32Bytes() {
        HorusTrust.GOLDEN_PUBKEYS.forEach { assertEquals(32, HorusTrust.b64uDecode(it).size) }
    }
}
