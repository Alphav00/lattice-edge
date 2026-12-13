package dev.lattice.edge.ime

import dev.lattice.edge.ime.data.CloudRuleEntity
import dev.lattice.edge.ime.data.toCloudRule
import org.junit.Assert.assertEquals
import org.junit.Test

/** The stored row and the core rule: one mapping, so the keyboard, the app and the policy cannot drift. */
class CloudRuleMappingTest {
    @Test fun a_stored_row_maps_to_the_core_rule() {
        val row = CloudRuleEntity("com.app|POLISH", "com.app", "POLISH", true, 7L)
        assertEquals(CloudRule("com.app", "POLISH", true), row.toCloudRule())
        assertEquals(CloudRule("com.app", "POLISH", false), row.copy(enabled = false).toCloudRule())
        assertEquals(CloudRule("com.app", "POLISH", true), row.copy(id = "com.app|POLISH").toCloudRule())
    }
}
