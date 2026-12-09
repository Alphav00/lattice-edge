package dev.lattice.edge.screen

import dev.lattice.edge.ime.CloudRule
import dev.lattice.edge.ime.ImeAction
import dev.lattice.edge.ime.ImeRouterPolicy
import dev.lattice.edge.ime.RefineAction
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import dev.lattice.edge.router.RouteRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTurnTest {
    private val pkg = "com.android.chrome"
    private val snap = ScreenSnapshot(ScreenSource.ACCESSIBILITY, pkg, "Chrome", null, listOf(ScreenNode("hello")))
    private val rule = CloudRule(pkg, "SCREEN", true)

    private fun cloud(rules: List<CloudRule>, everywhere: Boolean = false, private: Boolean = false) =
        ImeRouterPolicy.cloudAllowed(rules, pkg, ImeAction.Screen, allowEverywhere = everywhere, privateMode = private)

    @Test fun screen_is_denied_by_default() = assertFalse(cloud(emptyList()))

    @Test fun allow_everywhere_does_not_open_screen() = assertFalse(cloud(emptyList(), everywhere = true))

    @Test fun a_rule_for_another_action_does_not_open_screen() {
        assertFalse(cloud(listOf(CloudRule(pkg, "POLISH", true))))
        assertFalse(ImeRouterPolicy.cloudAllowed(listOf(rule), pkg, ImeAction.Refine(RefineAction.POLISH)))
    }

    @Test fun a_per_app_screen_rule_opens_it() = assertTrue(cloud(listOf(rule)))

    @Test fun a_disabled_or_foreign_rule_does_not() {
        assertFalse(cloud(listOf(rule.copy(enabled = false))))
        assertFalse(cloud(listOf(rule.copy(hostPackage = "com.other"))))
    }

    @Test fun a_star_rule_does_not_open_screen() = assertFalse(cloud(listOf(CloudRule("*", "SCREEN", true))))

    @Test fun private_mode_beats_the_rule() = assertFalse(cloud(listOf(rule), private = true))

    @Test fun action_key_is_SCREEN() = assertEquals("SCREEN", ImeAction.Screen.key)

    private fun prep(rules: List<CloudRule>, private: Boolean = false, s: ScreenSnapshot = snap) =
        ScreenTurn.prepare(s, emptySet(), "dev.lattice.edge", ScreenDenyList.DEFAULT, rules, private)

    @Test fun prepare_without_a_rule_gives_on_device_blocks_only() {
        val r = prep(emptyList()) as ScreenPrep.Ready
        assertFalse(r.blocks.cloudAllowed); assertTrue(r.blocks.cloud.isEmpty); assertFalse(r.blocks.local.isEmpty)
    }

    @Test fun prepare_with_a_rule_fills_the_cloud_block() {
        val r = prep(listOf(rule)) as ScreenPrep.Ready
        assertTrue(r.blocks.cloudAllowed); assertFalse(r.blocks.cloud.isEmpty)
    }

    @Test fun prepare_in_private_mode_never_fills_the_cloud_block() {
        val r = prep(listOf(rule), private = true) as ScreenPrep.Ready
        assertFalse(r.blocks.cloudAllowed); assertTrue(r.blocks.cloud.isEmpty)
    }

    @Test fun prepare_refuses_a_refused_snapshot() {
        assertEquals(ScreenRefusal.NO_HOST, (prep(listOf(rule), s = snap.copy(hostPackage = null)) as ScreenPrep.Refused).reason)
        assertEquals(ScreenRefusal.DENY_LIST, (prep(listOf(rule), s = snap.copy(hostPackage = "com.venmo")) as ScreenPrep.Refused).reason)
    }

    @Test fun attach_makes_a_denied_turn_private_and_switches_tools_off() {
        val base = RouteRequest(listOf(ChatMsg(Role.USER, "q")), private = false, toolsEnabled = true)
        val denied = ScreenTurn.attach(base, (prep(emptyList()) as ScreenPrep.Ready).blocks)
        assertTrue(denied.private); assertFalse(denied.toolsEnabled); assertTrue(denied.ephemeral)
        val allowed = ScreenTurn.attach(base, (prep(listOf(rule)) as ScreenPrep.Ready).blocks)
        assertFalse(allowed.private); assertFalse(allowed.toolsEnabled); assertTrue(allowed.ephemeral)
        assertNull(base.screen)
    }

    @Test fun attach_keeps_a_private_turn_private() {
        val base = RouteRequest(listOf(ChatMsg(Role.USER, "q")), private = true)
        assertTrue(ScreenTurn.attach(base, (prep(listOf(rule)) as ScreenPrep.Ready).blocks).private)
    }
}
