package dev.lattice.edge.defense

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The check a system-agent call passes before any strike-back action runs. */
class AgentRequestTest {

    @Test fun a_normal_package_name_is_accepted_and_trimmed() {
        assertEquals("com.example.app", AgentRequest.packageName("  com.example.app  "))
        assertEquals("a.b", AgentRequest.packageName("a.b"))
        assertEquals("com.example.my_app2", AgentRequest.packageName("com.example.my_app2"))
    }

    @Test fun a_string_that_is_not_a_package_name_is_refused() {
        for (bad in listOf(
            "",
            "   ",
            "nodot",
            ".com.example",
            "com..example",
            "com.example.",
            "com.1example",
            "com.exa-mple",
            "com.exa mple",
            "com." + "a".repeat(AgentRequest.MAX_PACKAGE_NAME),
        )) {
            assertNull("must refuse \"$bad\"", AgentRequest.packageName(bad))
        }
    }

}
