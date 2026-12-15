package dev.lattice.edge.mcp

import org.junit.Test
import org.junit.Assert.assertEquals

class McpReadPolicyTest {
    private fun t(name: String, labeled: Boolean = false, read: Boolean = false) =
        McpTool(name = name, description = "d", example = "{}", isRead = read, labeled = labeled)

    @Test fun offLeavesUnlabeledAsWrite() {
        val out = McpNaming.applyReadPolicy(listOf(t("search_web")), unlabeledRead = false)
        assertEquals(false, out.single().isRead)
    }

    @Test fun onMakesLookupToolsRead() {
        val out = McpNaming.applyReadPolicy(listOf(t("search_web"), t("fetch"), t("get_current_time")), unlabeledRead = true)
        assertEquals(listOf(true, true, true), out.map { it.isRead })
    }

    @Test fun onKeepsWriteSoundingToolsWrite() {
        val names = listOf("firecrawl_monitor_delete", "kb_reindex", "portal_toggle_servers", "firecrawl_crawl", "upload_file")
        val out = McpNaming.applyReadPolicy(names.map { t(it) }, unlabeledRead = true)
        assertEquals(names.map { false }, out.map { it.isRead })
    }

    @Test fun onNeverOverridesAServerLabel() {
        val out = McpNaming.applyReadPolicy(listOf(t("search", labeled = true, read = false)), unlabeledRead = true)
        assertEquals(false, out.single().isRead)
    }
}
