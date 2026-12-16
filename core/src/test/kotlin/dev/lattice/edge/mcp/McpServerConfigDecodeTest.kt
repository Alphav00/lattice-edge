package dev.lattice.edge.mcp

import org.junit.Assert.assertEquals
import org.junit.Test

class McpServerConfigDecodeTest {
    /** Exactly what 1106-1108 saved on the phone (no secret values: only SecretStore key names). */
    private val saved1108 = """[{"id":"6bea1d3b","name":"Lattice-portal","url":"https://lattice.pathofphi.com/mcp",""" +
        """"auth":{"type":"cf_access","idKey":"mcp_6bea1d3b_cf_id","secretKey":"mcp_6bea1d3b_cf_secret"},""" +
        """"writeOn":true,"unlabeledRead":true}]"""

    @Test fun removedFieldDoesNotDropTheServer() {
        val list = McpServerConfig.decodeList(saved1108)
        assertEquals(1, list.size)
        assertEquals("6bea1d3b", list.single().id)
        assertEquals(true, list.single().writeOn)
        assertEquals(emptySet<String>(), list.single().readTools)
    }

    @Test fun emptyAndBrokenInputGiveNoServers() {
        assertEquals(0, McpServerConfig.decodeList(null).size)
        assertEquals(0, McpServerConfig.decodeList("not json").size)
    }
}
