package dev.lattice.edge.egress

import org.junit.Assert.assertTrue
import org.junit.Test

class HttpBoardEgressTransportTest {
    @Test
    fun client_hasCallTimeout() {
        val transport = HttpBoardEgressTransport(HttpBoardEgressTransport.EndpointConfig(baseUrl = ""))
        assertTrue("callTimeoutMillis must be positive", transport.client.callTimeoutMillis > 0)
    }
}
