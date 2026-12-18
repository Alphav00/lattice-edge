package dev.lattice.edge.net

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import dev.lattice.edge.router.RouteRequest
import dev.lattice.edge.router.offDeviceToolsAllowed
import dev.lattice.edge.tools.LocalTools
import dev.lattice.edge.tools.ToolBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** S2: when the network tools are offered, and when the user's Access token may go with a search. */
class WebSearchAccessTest {
    @Test fun fetch_url_is_offered_alone_until_search_is_set_up() {
        assertEquals(listOf(LocalTools.FETCH_URL), WebSearchAccess.offered("").map { it.name })
        assertEquals(listOf(LocalTools.FETCH_URL), WebSearchAccess.offered("http://search.example.com").map { it.name })
        assertEquals(listOf(LocalTools.FETCH_URL, LocalTools.WEB_SEARCH), WebSearchAccess.offered("https://search.example.com").map { it.name })
    }

    @Test fun the_token_goes_only_to_an_https_search_address_with_both_halves_set() {
        assertTrue(WebSearchAccess.sendsToken("https://search.example.com", "id.access", "secret"))
        assertFalse(WebSearchAccess.sendsToken("http://search.example.com", "id.access", "secret"))
        assertFalse(WebSearchAccess.sendsToken("https://search.example.com", "", "secret"))
        assertFalse(WebSearchAccess.sendsToken("https://search.example.com", "id.access", "  "))
        assertFalse(WebSearchAccess.sendsToken("", "id.access", "secret"))
    }

    @Test fun the_scheme_case_does_not_matter_and_a_lone_half_never_sends() {
        assertTrue(WebSearchAccess.isHttpsAddress(" HTTPS://search.example.com "))
        assertFalse(WebSearchAccess.isHttpsAddress("http://search.example.com"))
        assertTrue(WebSearchAccess.sendsToken("HTTPS://search.example.com", "id.access", "secret"))
        assertFalse(WebSearchAccess.sendsToken("HTTPS://search.example.com", "id.access", ""))
    }

    @Test fun network_tools_are_not_in_the_on_phone_set_but_gemma_can_bind_them() {
        assertTrue(LocalTools.specs.none { it.name in LocalTools.NETWORK })
        assertTrue(LocalTools.networkSpecs.all { it.sideEffect })
        assertEquals(LocalTools.NETWORK, ToolBinding.forGemma(LocalTools.networkSpecs).names)
        assertEquals(LocalTools.FETCH_URL, LocalTools.spec(LocalTools.FETCH_URL)!!.name)
    }

    @Test fun a_private_turn_is_never_offered_the_off_device_set() {
        val h = listOf(ChatMsg(Role.USER, "read this page"))
        assertFalse(RouteRequest(h, private = true).offDeviceToolsAllowed())
        assertTrue(RouteRequest(h, private = false).offDeviceToolsAllowed())
    }
}
