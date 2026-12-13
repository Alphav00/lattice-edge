package dev.lattice.edge.horus

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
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
    private fun client(
        nowMs: Long = 1_000_000L,
        txt: TxtLookup = TxtLookup { error("unexpected TXT lookup") },
    ) = HorusClient(origin(), clock = { nowMs }, txt = txt, txtName = "_horus.test")

    private fun chart(seq: Int = 3, exp: Long = 2000, light: String = "GpFl3W") =
        """{"gate":{"seq":$seq,"exp":$exp},"character":{"light":"$light","period_s":120}}"""
            .encodeToByteArray()

    private fun txtRecord(
        chart: ByteArray,
        seq: Int = 3,
        exp: Long = 2000,
        light: String = "GpFl3W",
    ): String {
        val h = HorusTrust.b64u(HorusTrust.sha256(chart).copyOf(16))
        val body = "v=h3; seq=$seq; exp=$exp; light=$light; period=120s; h=$h"
        return body + "; sig=" + HorusTrust.b64u(golden.sign(body.encodeToByteArray()))
    }

    private fun enqueueEpoch(chart: ByteArray) {
        server.enqueue(MockResponse.Builder().body(chart.decodeToString()).build())
        server.enqueue(MockResponse.Builder().body(chart.decodeToString()).build())
        server.enqueue(MockResponse.Builder().body(HorusTrust.b64u(golden.sign(chart)) + "\n").build())
    }

    @Test fun readsAndVerifiesTheBeaconAndItsDnsRecord() {
        val chart = chart()
        var seen: String? = null
        enqueueEpoch(chart)
        val r = client(txt = { name -> seen = name; listOf(txtRecord(chart)) })
            .readBeacon(JdkEd25519, listOf(golden.publicKeyB64u))
        assertEquals(BeaconState.FRESH, r.state)
        assertTrue(r.detail.contains("DNS beacon"))
        assertEquals("_horus.test", seen)
        assertEquals("/.well-known/horus.json", server.takeRequest().target)
        assertEquals("/.well-known/horus/3.json", server.takeRequest().target)
        assertEquals("/.well-known/horus/3.json.sig", server.takeRequest().target)
    }

    @Test fun aDnsRecordForOtherChartBytesIsUnverified() {
        enqueueEpoch(chart())
        val r = client(txt = { listOf(txtRecord("other-chart".encodeToByteArray())) })
            .readBeacon(JdkEd25519, listOf(golden.publicKeyB64u))
        assertEquals(BeaconState.UNVERIFIED, r.state)
        assertTrue(r.detail.contains("h does not match"))
    }

    @Test fun aMissingDnsRecordFailsClosed() {
        enqueueEpoch(chart())
        val r = client(txt = { throw IllegalStateException("blocked") })
            .readBeacon(JdkEd25519, listOf(golden.publicKeyB64u))
        assertEquals(BeaconState.UNVERIFIED, r.state)
        assertTrue(r.detail.contains("DNS beacon unavailable"))
    }

    @Test fun dohReadsOneQuotedTxtRecord() {
        server.enqueue(
            MockResponse.Builder()
                .body("""{"Status":0,"Answer":[{"type":16,"data":"\"v=h3; a=b\""}]}""")
                .build(),
        )
        val lookup = DohTxtLookup(OkHttpClient(), server.url("/dns-query").toString())
        assertEquals(listOf("v=h3; a=b"), lookup.lookup("_horus.example"))
        val target = server.takeRequest().target
        assertTrue(target.startsWith("/dns-query?"))
        assertTrue(target.contains("name=_horus.example"))
        assertTrue(target.contains("type=TXT"))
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
