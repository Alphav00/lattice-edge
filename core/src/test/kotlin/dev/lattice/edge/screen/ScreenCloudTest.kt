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
        assertTrue("Chrome" in w); assertTrue("Private mode" in w); assertTrue("phone numbers" in w)
    }

    @Test fun cloud_mask_removes_emails_and_phone_numbers() {
        assertEquals("Mail [email] now", ScreenRedactor.maskForCloud("Mail ana.b+x@mail.example.com now"))
        assertEquals("Call [phone]", ScreenRedactor.maskForCloud("Call +1 (555) 123-4567"))
        assertEquals("Call [phone] today", ScreenRedactor.maskForCloud("Call 555-1234 today"))
        assertEquals("Tel: [phone]", ScreenRedactor.maskForCloud("Tel: 020 7946 0958"))
    }

    @Test fun cloud_mask_covers_neighbouring_numbers_odd_separators_and_cut_addresses() {
        assertEquals("[phone]", ScreenRedactor.maskForCloud("555-123-4567 555-987-6543"))
        assertEquals("[phone]", ScreenRedactor.maskForCloud("+44 20 7946 0958 2026-12-09"))
        assertEquals("[phone]: mobile", ScreenRedactor.maskForCloud("555-123-4567: mobile"))
        assertEquals("Tel.[phone]", ScreenRedactor.maskForCloud("Tel.555-123-4567"))
        assertEquals("[phone]", ScreenRedactor.maskForCloud("555\u00A0123\u00A04567"))
        assertEquals("[phone]", ScreenRedactor.maskForCloud("555\u2011123\u20114567"))
        assertEquals("From [email]…", ScreenRedactor.maskForCloud("From ana.longname@examp…"))
    }

    @Test fun cloud_mask_keeps_dates_times_prices_and_short_numbers() {
        listOf(
            "Due 2026-12-09 20:40", "On 12/09/2026", "On 09.12.2026", "Total $1,234.56", "Room 1204",
            "Version 1.2.3", "Order #12345", "Score 3-1", "10:30 am", "Meet 2026-12-09 at 10:30",
        ).forEach { assertEquals(it, ScreenRedactor.maskForCloud(it)) }
    }

    @Test fun cloud_block_is_masked_but_on_device_blocks_are_not() {
        val snap = ScreenSnapshot(
            ScreenSource.ACCESSIBILITY, "com.google.android.gm", "Gmail", "Inbox ana@example.com",
            listOf(ScreenNode("From ana@example.com"), ScreenNode("Call me on 555-123-4567"), ScreenNode("From bo@example.com")),
        )
        val b = ScreenContext.blocks(snap, cloudAllowed = true)
        assertTrue("ana@example.com" in b.local.text)
        assertTrue("555-123-4567" in b.nano.text)
        val cloud = b.forEngine(EngineId.OWUI).text
        assertFalse("@example.com" in cloud)
        assertFalse("555-123-4567" in cloud)
        assertTrue("Title: Inbox [email]" in cloud)
        assertTrue("- Call me on [phone]" in cloud)
        // Two lines that differ only by the masked address become one.
        assertEquals(1, Regex("- From \\[email]").findAll(cloud).count())
    }

    @Test fun no_cloud_block_without_the_rule_whatever_the_masking() {
        val snap = ScreenSnapshot(ScreenSource.ACCESSIBILITY, "com.a", null, null, listOf(ScreenNode("hello")))
        val b = ScreenContext.blocks(snap, cloudAllowed = false)
        assertTrue(b.cloud.isEmpty)
        assertTrue(b.forEngine(EngineId.OWUI).isEmpty)
    }
}
