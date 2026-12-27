package dev.lattice.edge.net

import org.junit.Assert.assertTrue
import org.junit.Test

class CfAccessTest {
    @Test
    fun noRedirectClient_hasCallTimeout() {
        val client = CfAccess.noRedirectClientBuilder().build()
        assertTrue("callTimeoutMillis must be positive", client.callTimeoutMillis > 0)
    }
}
