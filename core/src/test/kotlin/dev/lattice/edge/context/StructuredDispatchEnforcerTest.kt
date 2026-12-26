package dev.lattice.edge.context

import dev.lattice.edge.context.StructuredDispatchEnforcer.EnforcementResult
import dev.lattice.edge.context.StructuredDispatchEnforcer.EnforcementStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StructuredDispatchEnforcerTest {
    private val sourcePkg = "com.discord"
    private val ts = 1_798_266_578_000L

    private fun validJson(
        issuedTools: String = """["github:pull_request_read","github:create_pr"]""",
        agentRole: String = "Builder (fenced branch)",
        travelingSummary: String = "Verified base commit 0d9b1d56 with zero out-of-fence edits.",
        winningStrategy: String = "a".repeat(45),
        leadGainingMove: String = "b".repeat(42),
        gangsterStyleMove: String = "c".repeat(99),
        keyEntities: String = """{"repo":"Alphav00/lattice-edge","base_sha":"0d9b1d56"}""",
        winningMessages: String = """{"agent_a":"Alpha ready for dispatch.","agent_b":"Beta fence verified.","agent_c":"Gamma receipt sealed."}""",
        extraTopLevel: String = "",
    ): String {
        val tail = if (extraTopLevel.isNotEmpty()) ",$extraTopLevel" else ""
        return """{
            "issued_tools": $issuedTools,
            "agent_role": "$agentRole",
            "traveling_summary": "$travelingSummary",
            "winning_strategy": "$winningStrategy",
            "lead_gaining_move": "$leadGainingMove",
            "gangster_style_move": "$gangsterStyleMove",
            "key_entities": $keyEntities,
            "winning_messages": $winningMessages$tail
        }""".trimIndent()
    }

    @Test
    fun valid_payload_decomposes_into_three_agent_handoff_packets() {
        val result = StructuredDispatchEnforcer.inspectNotification(
            sourcePackage = sourcePkg,
            rawText = validJson(),
            receivedAtMs = ts,
        )

        assertTrue("Expected Valid but got $result", result is EnforcementResult.Valid)
        val valid = result as EnforcementResult.Valid
        assertEquals(EnforcementStatus.VALID, valid.status)
        assertEquals(sourcePkg, valid.sourcePackage)
        assertEquals(ts, valid.receivedAtMs)
        assertNull(valid.payload.dagMetadata)

        assertEquals(3, valid.packets.size)
        assertEquals(listOf("agent_a", "agent_b", "agent_c"), valid.packets.map { it.targetAgent })

        val expectedMessages = mapOf(
            "agent_a" to "Alpha ready for dispatch.",
            "agent_b" to "Beta fence verified.",
            "agent_c" to "Gamma receipt sealed.",
        )
        for (packet in valid.packets) {
            assertEquals("Builder (fenced branch)", packet.agentRole)
            assertEquals(listOf("github:pull_request_read", "github:create_pr"), packet.issuedTools)
            assertEquals("Verified base commit 0d9b1d56 with zero out-of-fence edits.", packet.travelingSummary)
            assertEquals("a".repeat(45), packet.winningStrategy)
            assertEquals(
                mapOf("repo" to "Alphav00/lattice-edge", "base_sha" to "0d9b1d56"),
                packet.keyEntities,
            )
            assertEquals(expectedMessages[packet.targetAgent], packet.winningMessage)
            assertEquals(sourcePkg, packet.sourcePackage)
            assertEquals(ts, packet.receivedAtMs)
        }
    }

    @Test
    fun valid_fenced_markdown_json_with_optional_dag_metadata_succeeds() {
        val dagFields = "\"loop_stage\":\"VERIFY\",\"dag_node\":\"node_07\",\"parent_hash\":\"sha256:abc123\",\"verdict\":\"PASS\",\"max_retries\":2"
        val wrapped = "Incoming dispatch envelope:\n```json\n${validJson(extraTopLevel = dagFields)}\n```\nDone."

        val result = StructuredDispatchEnforcer.inspectNotification(sourcePkg, wrapped, ts)
        assertTrue("Expected Valid but got $result", result is EnforcementResult.Valid)
        val valid = result as EnforcementResult.Valid
        val dag = valid.payload.dagMetadata
        assertNotNull(dag)
        assertEquals("VERIFY", dag!!.loopStage)
        assertEquals("node_07", dag.dagNode)
        assertEquals("sha256:abc123", dag.parentHash)
        assertEquals("PASS", dag.verdict)
        assertEquals(2, dag.maxRetries)
        assertTrue(valid.packets.all { it.dagMetadata == dag })
    }

    @Test
    fun non_schema_notification_text_is_ignored() {
        val cases = listOf(
            "",
            "   \n\t  ",
            "Hey, are you free for lunch around noon?",
            "Build finished with 0 warnings.",
            """{"status":"ok","count":3}""",
            "```json\n{\"hello\":\"world\"}\n```",
        )
        for (raw in cases) {
            val result = StructuredDispatchEnforcer.inspectNotification(sourcePkg, raw, ts)
            assertEquals("Expected IGNORED for <$raw> but got $result", EnforcementStatus.IGNORED, result.status)
            assertTrue(result is EnforcementResult.Ignored)
        }
    }

    @Test
    fun truncated_or_parser_torched_json_fails_closed_as_malformed() {
        val cases = listOf(
            """{"issued_tools": ["git"], "agent_role": "Builder""",
            "```json\n{\"issued_tools\": [\"git\"]\n",
            """{"issued_tools": ["git",], "agent_role": "Builder"}""",
            """["issued_tools", "agent_role"]""",
            """Dispatch: {"issued_tools":["git"],"agent_role":"Builder" """,
        )
        for (raw in cases) {
            val result = StructuredDispatchEnforcer.inspectNotification(sourcePkg, raw, ts)
            assertEquals("Expected MALFORMED for <$raw> but got $result", EnforcementStatus.MALFORMED, result.status)
            assertTrue(result is EnforcementResult.Malformed)
            assertTrue((result as EnforcementResult.Malformed).reason.isNotBlank())
        }
    }

    @Test
    fun missing_required_top_level_keys_are_rejected_with_exact_field_names() {
        val missing = """{
            "issued_tools": ["github:get_file"],
            "agent_role": "Auditor"
        }"""
        val result = StructuredDispatchEnforcer.inspectNotification(sourcePkg, missing, ts)
        assertTrue("Expected Invalid but got $result", result is EnforcementResult.Invalid)
        val fields = (result as EnforcementResult.Invalid).violations.map { it.field }.toSet()
        assertTrue("Expected missing travel summary: $fields", "traveling_summary" in fields)
        assertTrue("Expected missing winning_strategy: $fields", "winning_strategy" in fields)
        assertTrue("Expected missing lead_gaining_move: $fields", "lead_gaining_move" in fields)
        assertTrue("Expected missing gangster_style_move: $fields", "gangster_style_move" in fields)
        assertTrue("Expected missing key_entities: $fields", "key_entities" in fields)
        assertTrue("Expected missing winning_messages: $fields", "winning_messages" in fields)
    }

    @Test
    fun unknown_extra_keys_top_level_and_in_winning_messages_are_rejected() {
        val extraTop = validJson(extraTopLevel = "\"unexpected_key\":\"nope\"")
        val topResult = StructuredDispatchEnforcer.inspectNotification(sourcePkg, extraTop, ts)
        assertTrue(topResult is EnforcementResult.Invalid)
        assertTrue((topResult as EnforcementResult.Invalid).violations.any { it.field == "unexpected_key" })

        val extraAgent = validJson(
            winningMessages = """{"agent_a":"ok","agent_b":"ok","agent_c":"ok","agent_d":"extra"}""",
        )
        val nestedResult = StructuredDispatchEnforcer.inspectNotification(sourcePkg, extraAgent, ts)
        assertTrue(nestedResult is EnforcementResult.Invalid)
        assertTrue(
            (nestedResult as EnforcementResult.Invalid).violations.any { it.field == "winning_messages.agent_d" },
        )
    }

    @Test
    fun duplicate_and_empty_issued_tools_are_rejected() {
        val duplicateExact = validJson(issuedTools = """["git","git"]""")
        val r1 = StructuredDispatchEnforcer.inspectNotification(sourcePkg, duplicateExact, ts)
        assertTrue(r1 is EnforcementResult.Invalid)
        assertTrue((r1 as EnforcementResult.Invalid).violations.any { it.field == "issued_tools[1]" })

        val duplicateTrimmed = validJson(issuedTools = """["git"," git "]""")
        val r2 = StructuredDispatchEnforcer.inspectNotification(sourcePkg, duplicateTrimmed, ts)
        assertTrue(r2 is EnforcementResult.Invalid)
        assertTrue((r2 as EnforcementResult.Invalid).violations.any { it.field == "issued_tools[1]" })

        val emptyList = validJson(issuedTools = """[]""")
        val r3 = StructuredDispatchEnforcer.inspectNotification(sourcePkg, emptyList, ts)
        assertTrue(r3 is EnforcementResult.Invalid)
        assertTrue((r3 as EnforcementResult.Invalid).violations.any { it.field == "issued_tools" })
    }

    @Test
    fun whitespace_only_strings_are_rejected_across_contract_fields() {
        val blankFields = validJson(
            issuedTools = """["   "]""",
            agentRole = "   ",
            travelingSummary = "\t\n",
            keyEntities = """{"  ":"valid","ok":"   "}""",
            winningMessages = """{"agent_a":"   ","agent_b":"ok","agent_c":"ok"}""",
        )
        val result = StructuredDispatchEnforcer.inspectNotification(sourcePkg, blankFields, ts)
        assertTrue("Expected Invalid but got $result", result is EnforcementResult.Invalid)
        val fields = (result as EnforcementResult.Invalid).violations.map { it.field }.toSet()
        assertTrue("issued_tools[0]" in fields)
        assertTrue("agent_role" in fields)
        assertTrue("traveling_summary" in fields)
        assertTrue("key_entities.<blank>" in fields)
        assertTrue("key_entities.ok" in fields)
        assertTrue("winning_messages.agent_a" in fields)
    }

    @Test
    fun min_length_boundaries_fail_at_minus_one_and_pass_at_exact_threshold() {
        // 44 / 45
        val failWs = StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(winningStrategy = "a".repeat(44)), ts)
        assertTrue(failWs is EnforcementResult.Invalid)
        assertTrue((failWs as EnforcementResult.Invalid).violations.any { it.field == "winning_strategy" })
        assertTrue(StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(winningStrategy = "a".repeat(45)), ts) is EnforcementResult.Valid)

        // 41 / 42
        val failLg = StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(leadGainingMove = "b".repeat(41)), ts)
        assertTrue(failLg is EnforcementResult.Invalid)
        assertTrue((failLg as EnforcementResult.Invalid).violations.any { it.field == "lead_gaining_move" })
        assertTrue(StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(leadGainingMove = "b".repeat(42)), ts) is EnforcementResult.Valid)

        // 98 / 99
        val failGs = StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(gangsterStyleMove = "c".repeat(98)), ts)
        assertTrue(failGs is EnforcementResult.Invalid)
        assertTrue((failGs as EnforcementResult.Invalid).violations.any { it.field == "gangster_style_move" })
        assertTrue(StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(gangsterStyleMove = "c".repeat(99)), ts) is EnforcementResult.Valid)
    }

    @Test
    fun invalid_optional_dag_metadata_fails_closed() {
        val badDag = validJson(extraTopLevel = "\"verdict\":\"   \",\"max_retries\":-1")
        val result = StructuredDispatchEnforcer.inspectNotification(sourcePkg, badDag, ts)
        assertTrue(result is EnforcementResult.Invalid)
        val fields = (result as EnforcementResult.Invalid).violations.map { it.field }.toSet()
        assertTrue("verdict" in fields)
        assertTrue("max_retries" in fields)
    }
}
