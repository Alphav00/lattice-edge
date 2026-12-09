package dev.lattice.edge.screen

import dev.lattice.edge.ime.CloudRule
import dev.lattice.edge.ime.ImeAction
import dev.lattice.edge.ime.ImeRouterPolicy
import dev.lattice.edge.ime.SCREEN_RULE_ACTION
import dev.lattice.edge.model.EngineId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenCloudTest {
    private val own = "dev.lattice.edge"

    @Test fun rule_id_matches_the_keyboard_row_shape() {
        assertEquals("com.android.chrome|SCREEN", ScreenCloud.ruleId("com.android.chrome"))
    }

    @Test fun allowed_apps_counts_only_enabled_per_app_screen_rules() {
        val rules = listOf(
            CloudRule("com.b", SCREEN_RULE_ACTION, true),
            CloudRule("com.a", SCREEN_RULE_ACTION, true),
            CloudRule("com.c", SCREEN_RULE_ACTION, false),
            CloudRule("*", SCREEN_RULE_ACTION, true),
            CloudRule("com.d", "TIGHTEN", true),
            CloudRule("com.a", SCREEN_RULE_ACTION, true),
        )
        assertEquals(listOf("com.a", "com.b"), ScreenCloud.allowedApps(rules))
        assertTrue(ScreenCloud.isAllowed(rules, "com.a"))
        assertFalse(ScreenCloud.isAllowed(rules, "com.c"))
        assertFalse(ScreenCloud.isAllowed(rules, "com.d"))
    }

    @Test fun a_rule_written_by_the_switch_opens_the_policy_and_private_mode_still_wins() {
        val rule = CloudRule("com.a", SCREEN_RULE_ACTION, true)
        assertTrue(ImeRouterPolicy.cloudAllowed(listOf(rule), "com.a", ImeAction.Screen))
        assertFalse(ImeRouterPolicy.cloudAllowed(listOf(rule), "com.a", ImeAction.Screen, privateMode = true))
        assertFalse(ImeRouterPolicy.cloudAllowed(listOf(rule), "com.other", ImeAction.Screen))
    }

    @Test fun a_screen_rule_does_not_open_the_keyboard_cloud() {
        val rules = listOf(CloudRule("com.a", SCREEN_RULE_ACTION, true))
        assertFalse(ImeRouterPolicy.cloudOpenFor(rules, "com.a", allowEverywhere = false))
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.a", ImeAction.MacroRun))
        assertTrue(ImeRouterPolicy.cloudOpenFor(rules + CloudRule("com.a", "POLISH", true), "com.a", allowEverywhere = false))
    }

    @Test fun switch_is_not_offered_where_the_screen_is_never_read_or_private_mode_is_on() {
        val deny = ScreenDenyList.DEFAULT
        assertTrue(ScreenCloud.offerable(ScreenHost("com.android.chrome", "Chrome"), emptySet(), own, deny, false))
        assertFalse(ScreenCloud.offerable(ScreenHost("com.android.chrome"), emptySet(), own, deny, privateMode = true))
        assertFalse(ScreenCloud.offerable(null, emptySet(), own, deny, false))
        assertFalse(ScreenCloud.offerable(ScreenHost(" "), emptySet(), own, deny, false))
        assertFalse(ScreenCloud.offerable(ScreenHost(own), emptySet(), own, deny, false))
        assertFalse(ScreenCloud.offerable(ScreenHost("com.secret"), setOf("com.secret"), own, deny, false))
        assertFalse(ScreenCloud.offerable(ScreenHost("com.bitwarden.app"), emptySet(), own, deny, false))
    }

    @Test fun warning_names_the_app_and_private_mode() {
        val w = ScreenCloud.warning("Chrome")
        assertTrue("Chrome" in w); assertTrue("Private mode" in w)
    }

    @Test fun cloud_block_carries_the_same_redacted_text_as_the_on_device_block() {
        val snap = ScreenSnapshot(
            ScreenSource.ACCESSIBILITY, "com.google.android.gm", "Gmail", null,
            listOf(ScreenNode("From ana@example.com"), ScreenNode("Call me on 555-123-4567")),
        )
        val b = ScreenContext.blocks(snap, cloudAllowed = true)
        assertEquals(b.local.text, b.forEngine(EngineId.OWUI).text)
    }

    @Test fun no_cloud_block_without_the_rule_whatever_the_masking() {
        val snap = ScreenSnapshot(ScreenSource.ACCESSIBILITY, "com.a", null, null, listOf(ScreenNode("hello")))
        val b = ScreenContext.blocks(snap, cloudAllowed = false)
        assertTrue(b.cloud.isEmpty)
        assertTrue(b.forEngine(EngineId.OWUI).isEmpty)
    }
}
