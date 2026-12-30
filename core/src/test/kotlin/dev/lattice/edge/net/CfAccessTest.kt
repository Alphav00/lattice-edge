package dev.lattice.edge.net

import dev.lattice.edge.gate.GateResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CfAccessTest {
    @Test
    fun noRedirectClient_hasCallTimeout() {
        val client = CfAccess.noRedirectClientBuilder().build()
        assertTrue("callTimeoutMillis must be positive", client.callTimeoutMillis > 0)
    }

    @Test
    fun validateHandshakeHeaders_acceptsValidVersionAndNonce() {
        val res = CfAccess.validateHandshakeHeaders(CfAccess.PROTOCOL_VERSION, "nonce-123456")
        assertTrue(res is GateResult.Pass)
        assertEquals(CfAccess.PROTOCOL_VERSION to "nonce-123456", (res as GateResult.Pass).value)
    }

    @Test
    fun validateHandshakeHeaders_rejectsWrongOrMissingVersion() {
        assertTrue(CfAccess.validateHandshakeHeaders(null, "nonce-123456") is GateResult.HardStop)
        assertTrue(CfAccess.validateHandshakeHeaders("2.0", "nonce-123456") is GateResult.HardStop)
    }

    @Test
    fun validateHandshakeHeaders_rejectsShortOrMalformedNonce() {
        assertTrue(CfAccess.validateHandshakeHeaders(CfAccess.PROTOCOL_VERSION, "short") is GateResult.HardStop)
        assertTrue(CfAccess.validateHandshakeHeaders(CfAccess.PROTOCOL_VERSION, "bad nonce value") is GateResult.HardStop)
        assertTrue(CfAccess.validateHandshakeHeaders(CfAccess.PROTOCOL_VERSION, "TODO_NONCE") is GateResult.HardStop)
    }
}
