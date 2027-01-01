package dev.lattice.edge.egress

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class HttpBoardEgressTransportTest {
    private fun fakeEntry(): BoardEgressEntry = BoardEgressEntry(
        id = "entry-12345678",
        targetSeat = "S1_BUILDER",
        senderSeat = "HUMAN_AUTHORITY",
        message = "ping",
        boldMove = null,
        payloadJson = "{\"message\":\"ping\"}",
        status = EgressStatus.QUEUED,
        timestampUtc = "2027-01-01T00:00:00Z",
    )

    private fun fakeClient(handler: (Interceptor.Chain) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .followRedirects(false)
            .addInterceptor { chain -> handler(chain) }
            .build()

    @Test
    fun client_hasCallTimeout() {
        val transport = HttpBoardEgressTransport(HttpBoardEgressTransport.EndpointConfig(baseUrl = ""))
        assertTrue("callTimeoutMillis must be positive", transport.client.callTimeoutMillis > 0)
        assertEquals(TelemetryBindingState.DISCONNECTED, transport.bindingState)
        assertEquals(TelemetryBindingState.DISCONNECTED, transport.telemetrySnapshot().bindingState)
    }

    @Test
    fun loopback_reportsLoopbackNeverLive_andBoundsStateHistory() {
        val loopback = LocalLoopbackTransport(maxFrames = 8, maxStateHistory = 5)
        assertEquals(TelemetryBindingState.DISCONNECTED, loopback.bindingState)

        repeat(6) {
            loopback.connect()
            loopback.disconnect()
        }
        loopback.connect()

        val snap = loopback.telemetrySnapshot()
        assertEquals(TelemetryBindingState.LOOPBACK, snap.bindingState)
        assertEquals(LoopbackConnectionState.CONNECTED, snap.connectionState)
        assertEquals(5, snap.stateHistory.size)
        assertTrue(snap.keyframeCount >= 1)
    }

    @Test
    fun nonHttpsEndpoint_failsClosed() {
        val transport = HttpBoardEgressTransport(
            config = HttpBoardEgressTransport.EndpointConfig(baseUrl = "http://insecure.example.test"),
        )
        val result = transport.send(fakeEntry())
        assertTrue(result is EgressSendResult.TransportError)
        assertTrue((result as EgressSendResult.TransportError).message.startsWith("INVALID_ENDPOINT"))
        assertEquals(TelemetryBindingState.DISCONNECTED, transport.bindingState)
    }

    @Test
    fun blankReceiptId_failsClosedWithMissingReceiptIdAndNeverFlipsLive() {
        val client = fakeClient { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "application/json")
                .header("X-Receipt-Id", "   ")
                .body("{\"ok\":true}".toResponseBody("application/json".toMediaType()))
                .build()
        }
        val transport = HttpBoardEgressTransport(
            config = HttpBoardEgressTransport.EndpointConfig(baseUrl = "https://agency.example.test"),
            clientOverride = client,
        )
        val result = transport.send(fakeEntry())
        assertTrue(result is EgressSendResult.TransportError)
        val err = result as EgressSendResult.TransportError
        assertTrue("Expected MISSING_RECEIPT_ID, got ${err.message}", err.message.contains("MISSING_RECEIPT_ID"))
        assertEquals(TelemetryBindingState.DISCONNECTED, transport.bindingState)
        assertEquals(EgressStatus.FAILED, err.entry?.status)
    }

    @Test
    fun cloudflareAccessHtmlRejection_failsClosedWithAccessRejected() {
        val client = fakeClient { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "text/html; charset=utf-8")
                .body("<html>cloudflareaccess login</html>".toResponseBody("text/html".toMediaType()))
                .build()
        }
        val transport = HttpBoardEgressTransport(
            config = HttpBoardEgressTransport.EndpointConfig(baseUrl = "https://agency.example.test"),
            clientOverride = client,
        )
        val result = transport.send(fakeEntry())
        assertTrue(result is EgressSendResult.TransportError)
        val err = result as EgressSendResult.TransportError
        assertTrue("Expected ACCESS_REJECTED_200, got ${err.message}", err.message.contains("ACCESS_REJECTED_200"))
        assertEquals(TelemetryBindingState.DISCONNECTED, transport.bindingState)
    }

    @Test
    fun timeoutAndIoErrors_scrubSensitiveTokens() {
        val secret = "sk-testsecretvalue1234567890"
        val timeoutClient = fakeClient {
            throw SocketTimeoutException("read timeout Authorization: Bearer $secret")
        }
        val timeoutTransport = HttpBoardEgressTransport(
            config = HttpBoardEgressTransport.EndpointConfig(baseUrl = "https://agency.example.test"),
            clientOverride = timeoutClient,
        )
        val tResult = timeoutTransport.send(fakeEntry()) as EgressSendResult.TransportError
        assertTrue(tResult.message.startsWith("TIMEOUT:"))
        assertFalse("Secret leaked: ${tResult.message}", tResult.message.contains(secret))
        assertTrue(tResult.message.contains("[REDACTED]"))

        val ioClient = fakeClient {
            throw IOException("CF-Access-Client-Secret: topsecretvalue123456")
        }
        val ioTransport = HttpBoardEgressTransport(
            config = HttpBoardEgressTransport.EndpointConfig(baseUrl = "https://agency.example.test"),
            clientOverride = ioClient,
        )
        val ioResult = ioTransport.send(fakeEntry()) as EgressSendResult.TransportError
        assertTrue(ioResult.message.startsWith("OFFLINE_IO:"))
        assertFalse("Secret leaked: ${ioResult.message}", ioResult.message.contains("topsecretvalue123456"))
        assertTrue(ioResult.message.contains("[REDACTED]"))
    }

    @Test
    fun validReceiptId_acceptsAndFlipsLive() {
        val client = fakeClient { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "application/json")
                .header("X-Receipt-Id", "rcpt-live-001")
                .body("{\"ok\":true}".toResponseBody("application/json".toMediaType()))
                .build()
        }
        val transport = HttpBoardEgressTransport(
            config = HttpBoardEgressTransport.EndpointConfig(baseUrl = "https://agency.example.test"),
            clientOverride = client,
        )
        val result = transport.send(fakeEntry())
        assertTrue(result is EgressSendResult.Accepted)
        val accepted = result as EgressSendResult.Accepted
        assertEquals("rcpt-live-001", accepted.entry.receiptId)
        assertEquals(TelemetryBindingState.LIVE, transport.bindingState)
    }
}
