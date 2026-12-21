package dev.lattice.edge.screen

import dev.lattice.edge.ime.ImeAction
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

    @Test fun action_key_is_SCREEN() = assertEquals("SCREEN", ImeAction.Screen.key)

    private fun prep(s: ScreenSnapshot = snap) =
        ScreenTurn.prepare(s, emptySet(), "dev.lattice.edge", ScreenDenyList.DEFAULT)

    @Test fun prepare_gives_on_device_blocks() {
        val r = prep() as ScreenPrep.Ready
        assertFalse(r.blocks.local.isEmpty)
        assertFalse(r.blocks.nano.isEmpty)
    }

    @Test fun prepare_refuses_a_refused_snapshot() {
        assertEquals(ScreenRefusal.NO_HOST, (prep(snap.copy(hostPackage = null)) as ScreenPrep.Refused).reason)
        assertEquals(ScreenRefusal.DENY_LIST, (prep(snap.copy(hostPackage = "com.venmo")) as ScreenPrep.Refused).reason)
    }

    @Test fun prepare_refuses_a_never_ai_app() {
        val r = ScreenTurn.prepare(snap, setOf(pkg), "dev.lattice.edge", ScreenDenyList.DEFAULT)
        assertTrue(r is ScreenPrep.Refused)
    }

    @Test fun attach_makes_the_turn_private_and_switches_tools_off() {
        val base = RouteRequest(listOf(ChatMsg(Role.USER, "q")), private = false, toolsEnabled = true)
        val turn = ScreenTurn.attach(base, (prep() as ScreenPrep.Ready).blocks)
        assertTrue(turn.private)
        assertFalse(turn.toolsEnabled)
        assertTrue(turn.ephemeral)
        assertNull(base.screen)
    }

    @Test fun attach_keeps_a_private_turn_private() {
        val base = RouteRequest(listOf(ChatMsg(Role.USER, "q")), private = true)
        assertTrue(ScreenTurn.attach(base, (prep() as ScreenPrep.Ready).blocks).private)
    }
}
