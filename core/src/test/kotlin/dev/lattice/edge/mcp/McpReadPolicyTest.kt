package dev.lattice.edge.mcp

import org.junit.Assert.assertEquals
import org.junit.Test

class McpReadPolicyTest {
    private fun t(name: String, labeled: Boolean = false, read: Boolean = false) =
        McpTool(name = name, description = "d", example = "{}", isRead = read, labeled = labeled)

    @Test fun nothingMarkedKeepsUnlabeledToolsWrite() {
        val out = McpNaming.applyReadPolicy(listOf(t("search_web"), t("fetch")), userRead = emptySet())
        assertEquals(listOf(false, false), out.map { it.isRead })
    }

    @Test fun onlyUserMarkedToolsBecomeRead() {
        val out = McpNaming.applyReadPolicy(listOf(t("search_web"), t("fetch")), userRead = setOf("fetch"))
        assertEquals(listOf(false, true), out.map { it.isRead })
    }

    @Test fun aServerWriteLabelCannotBeOverridden() {
        val out = McpNaming.applyReadPolicy(listOf(t("search", labeled = true, read = false)), userRead = setOf("search"))
        assertEquals(false, out.single().isRead)
    }

    @Test fun suggestionsUseWholeWordAllowlist() {
        assertEquals(true, McpNaming.looksLikeRead("search_web"))
        assertEquals(true, McpNaming.looksLikeRead("get_settings"))
        assertEquals(false, McpNaming.looksLikeRead("getaway_tool"))
        assertEquals(false, McpNaming.looksLikeRead("searchAndReplace_all"))
        assertEquals(false, McpNaming.looksLikeRead("firecrawl_monitor_delete"))
        assertEquals(false, McpNaming.looksLikeRead("do_thing"))
    }
}
