package dev.lattice.edge.horus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HorusSigningTest {
    private val dev = JdkEd25519.TestSigner()

    @Test fun sightingSignatureMatchesWorkerCanonicalForm() {
        val s = Sighting(ok = true, seq = 12, latencyMs = 87, node = "pixel10", horusSeq = 12)
        val req = HorusSigning.signSighting(s, "edge-pixel10", dev, 1_765_000_000)
        assertEquals("""{"ok":true,"seq":12,"latency_ms":87,"node":"pixel10","horus_seq":12}""", req.body.decodeToString())
        assertEquals(86, req.sig.length)
        // Rebuild the message exactly as worker.bundle.js does.
        val msg = "1765000000|POST|/api/horus/sighting|${HorusTrust.sha256Hex(req.body)}".encodeToByteArray()
        assertTrue(JdkEd25519.verify(dev.rawPublic, HorusTrust.b64uDecode(req.sig), msg))
        assertEquals(mapOf("x-horus-agent" to "edge-pixel10", "x-horus-ts" to "1765000000", "x-horus-sig" to req.sig), req.headers)
    }

    @Test fun workerFieldRulesAreEnforcedBeforeSigning() {
        assertThrows(IllegalArgumentException::class.java) {
            HorusSigning.signSighting(Sighting(true, 1, 70_000, "pixel10"), "edge", dev, 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HorusSigning.signSighting(Sighting(true, 1, 1, "bad node!"), "edge", dev, 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HorusSigning.signSighting(Sighting(true, 1, 1, "n"), "has space", dev, 1)
        }
    }

    @Test fun noteRoundTripsAndDetectsTampering() {
        val note = HorusSigning.signNote("Truth-in-Light ⚛️", "edge-pixel10", dev, 1_765_000_000)
        assertTrue(HorusSigning.verifyNote(note, dev.rawPublic, JdkEd25519))
        assertFalse(HorusSigning.verifyNote(note.copy(text = "Truth-in-Dark"), dev.rawPublic, JdkEd25519))
        assertFalse(HorusSigning.verifyNote(note, JdkEd25519.TestSigner().rawPublic, JdkEd25519))
        assertTrue(note.render().startsWith("HORUS-SIGNED-NOTE v1\nagent: edge-pixel10\n"))
    }
}
