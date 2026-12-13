package dev.lattice.edge.horus

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HorusClientTest {
    private lateinit var server: MockWebServer
    private val golden = JdkEd25519.TestSigner()

    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.close() }

    private fun origin() = server.url("/").toString().trimEnd('/')
    private fun client(nowMs: Long = 1_000_000L) = HorusClient(origin(), clock = { nowMs })

    @Test fun readsAndVerifiesTheBeacon() {
        val chart = """{"gate":{"seq":3,"exp":2000},"character":{"light":"GpFl3W","period_s":120}}""".encodeToByteArray()
        server.enqueue(MockResponse.Builder().body(chart.decodeToString()).build())
        server.enqueue(MockResponse.Builder().body(chart.decodeToString()).build())
        server.enqueue(MockResponse.Builder().body(HorusTrust.b64u(golden.sign(chart)) + "\n").build())
        val r = client().readBeacon(JdkEd25519, listOf(golden.publicKeyB64u))
        assertEquals(BeaconState.FRESH, r.state)
        assertEquals("/.well-known/horus.json", server.takeRequest().target)
        assertEquals("/.well-known/horus/3.json", server.takeRequest().target)
        assertEquals("/.well-known/horus/3.json.sig", server.takeRequest().target)
    }

    @Test fun aliasErrorIsUnreachable() {
        server.enqueue(MockResponse.Builder().code(404).body("""{"error":"no_epoch"}""").build())
        assertEquals(BeaconState.UNREACHABLE, client().readBeacon(JdkEd25519).state)
    }

    @Test fun uploadSendsSignedHeadersAndParsesStatus() {
        server.enqueue(MockResponse.Builder().code(202).body("""{"status":"recorded"}""").build())
        val req = HorusSigning.signSighting(Sighting(true, 3, 10, "pixel10"), "edge-pixel10", golden, 1_765_000_000)
        val res = client().upload(req)
        assertTrue(res.accepted)
        assertEquals("recorded", res.status)
        val got = server.takeRequest()
        assertEquals("POST", got.method)
        assertEquals("edge-pixel10", got.headers["x-horus-agent"])
        assertEquals(req.sig, got.headers["x-horus-sig"])
        assertEquals(req.body.decodeToString(), got.body!!.utf8())
    }

    @Test fun uploadReportsWorkerErrorWord() {
        server.enqueue(MockResponse.Builder().code(401).body("""{"error":"unknown_agent"}""").build())
        val req = HorusSigning.signSighting(Sighting(true, 3, 10, "pixel10"), "edge-pixel10", golden, 1)
        val res = client().upload(req)
        assertFalse(res.accepted)
        assertEquals("unknown_agent", res.status)
    }

    @Test fun fetchesTheDeployedManifestShapeAndRefusesAnExtension() {
        val bytes = "manifest".encodeToByteArray()
        val sha = HorusTrust.sha256Hex(bytes)
        server.enqueue(MockResponse.Builder().body("manifest").build())
        assertEquals("manifest", client().fetchManifest("${origin()}/v1/manifests/$sha").decodeToString())
        // The live Worker answers this with 400 "manifests take no extension"; the client refuses it first.
        assertThrows(IllegalArgumentException::class.java) {
            client().fetchManifest("${origin()}/v1/manifests/$sha.json")
        }
    }

    @Test fun skillBytesMustMatchTheShaInTheUrl() {
        val bytes = "bundle".encodeToByteArray()
        val sha = HorusTrust.sha256Hex(bytes)
        server.enqueue(MockResponse.Builder().body("bundle").build())
        assertEquals("bundle", client().fetchArtifact("${origin()}/v1/artifacts/$sha.zip").decodeToString())
        server.enqueue(MockResponse.Builder().body("tampered").build())
        assertThrows(IllegalArgumentException::class.java) {
            client().fetchArtifact("${origin()}/v1/artifacts/$sha.zip")
        }
        assertThrows(IllegalArgumentException::class.java) {
            client().fetchArtifact("https://evil.example/v1/artifacts/$sha.zip")
        }
    }

    @Test fun refusesABundleOverTheGivenCap() {
        val bytes = "bundle".encodeToByteArray()
        val sha = HorusTrust.sha256Hex(bytes)
        server.enqueue(MockResponse.Builder().body("bundle").build())
        val e = assertThrows(IllegalArgumentException::class.java) {
            client().fetchArtifact("${origin()}/v1/artifacts/$sha.zip", maxBytes = 3)
        }
        assertEquals("response too large", e.message)
    }

    @Test fun rejectsTheWrongRoleOrASmuggledPathBeforeAnyRequest() {
        val sha = "0".repeat(64)
        assertThrows(IllegalArgumentException::class.java) {
            client().fetchManifest("${origin()}/v1/artifacts/$sha.zip")
        }
        assertThrows(IllegalArgumentException::class.java) {
            client().fetchArtifact("${origin()}/v1/manifests/$sha")
        }
        assertThrows(IllegalArgumentException::class.java) {
            client().fetchManifest("${origin()}/foo/v1/manifests/$sha")
        }
        assertThrows(IllegalArgumentException::class.java) {
            client().fetchArtifact("${origin()}/v1/artifacts/$sha.zip?x=1")
        }
        assertEquals(0, server.requestCount)
    }
}
