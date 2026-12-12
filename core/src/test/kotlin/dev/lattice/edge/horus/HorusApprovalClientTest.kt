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

class HorusApprovalClientTest {
    private lateinit var server: MockWebServer
    private val device = JdkEd25519.TestSigner()

    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.close() }

    private fun origin() = server.url("/").toString().trimEnd('/')
    private fun client() = HorusApprovalClient(origin(), clock = { 1_797_040_000_000L })

    @Test fun fetchPendingSignsGetAndParsesItems() {
        val payload = """
            {
              "pending": [
                {
                  "schema_version": 1,
                  "id": "hsk_a1b2c3d4e5f6",
                  "repo": "Alphav00/horus",
                  "pr_number": 10,
                  "sha256_12": "0123456789ab",
                  "requester_seat": "builder",
                  "summary": "Add Approval Handshake Module",
                  "ttl_sec": 900,
                  "state": "PENDING",
                  "created_at": 1797040000,
                  "expires_at": 1797040900,
                  "updated_at": 1797040000
                }
              ],
              "count": 1,
              "ts": 1797040000
            }
        """.trimIndent()
        server.enqueue(MockResponse.Builder().code(200).body(payload).build())

        val items = client().fetchPending("chi-pixel10", device, nowS = 1_797_040_000L)
        assertEquals(1, items.size)
        assertEquals("hsk_a1b2c3d4e5f6", items[0].id)
        assertEquals("Alphav00/horus", items[0].repo)
        assertEquals(10, items[0].prNumber)
        assertEquals(ApprovalState.PENDING, items[0].state)

        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/v1/approvals/pending", req.target)
        assertEquals("chi-pixel10", req.headers["x-horus-agent"])
        assertEquals("1797040000", req.headers["x-horus-ts"])
        val expectedMsg = HorusSigning.canonical(1_797_040_000L, "GET", "/v1/approvals/pending", ByteArray(0))
        assertTrue(
            JdkEd25519.verify(
                HorusTrust.b64uDecode(device.publicKeyB64u),
                HorusTrust.b64uDecode(req.headers["x-horus-sig"]!!),
                expectedMsg,
            ),
        )
    }

    @Test fun submitDecisionSignsPostAndParsesReceipt() {
        val responseBody = """
            {
              "schema_version": 1,
              "id": "hsk_a1b2c3d4e5f6",
              "state": "APPROVED",
              "decision": {
                "decision": "APPROVED",
                "device_id": "chi-pixel10",
                "ts": 1797040010,
                "receipt_id": "rcpt_001122334455"
              }
            }
        """.trimIndent()
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("x-horus-audit-receipt", "rcpt_001122334455")
                .body(responseBody)
                .build(),
        )

        val res = client().submitDecision(
            id = "hsk_a1b2c3d4e5f6",
            decision = ApprovalState.APPROVED,
            agent = "chi-pixel10",
            signer = device,
            note = "LGTM",
            nowS = 1_797_040_010L,
        )
        assertTrue(res.accepted)
        assertEquals(ApprovalState.APPROVED, res.state)
        assertEquals("rcpt_001122334455", res.receiptId)

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/approvals/hsk_a1b2c3d4e5f6/decide", req.target)
        val bodyBytes = req.body!!.utf8().encodeToByteArray()
        val expectedMsg = HorusSigning.canonical(1_797_040_010L, "POST", "/v1/approvals/hsk_a1b2c3d4e5f6/decide", bodyBytes)
        assertTrue(
            JdkEd25519.verify(
                HorusTrust.b64uDecode(device.publicKeyB64u),
                HorusTrust.b64uDecode(req.headers["x-horus-sig"]!!),
                expectedMsg,
            ),
        )
    }

    @Test fun submitDecisionRejectsInvalidStateOrId() {
        assertThrows(IllegalArgumentException::class.java) {
            client().submitDecision("bad_id", ApprovalState.APPROVED, "chi-pixel10", device)
        }
        assertThrows(IllegalArgumentException::class.java) {
            client().submitDecision("hsk_a1b2c3d4e5f6", ApprovalState.PENDING, "chi-pixel10", device)
        }
        server.enqueue(MockResponse.Builder().code(410).body("""{"error":"expired"}""").build())
        val expired = client().submitDecision("hsk_a1b2c3d4e5f6", ApprovalState.DENIED, "chi-pixel10", device)
        assertFalse(expired.accepted)
        assertEquals("expired", expired.error)
    }
}
