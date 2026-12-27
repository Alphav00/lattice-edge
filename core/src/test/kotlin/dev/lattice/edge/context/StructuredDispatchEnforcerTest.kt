package dev.lattice.edge.context

import dev.lattice.edge.context.StructuredDispatchEnforcer.EnforcementResult
import dev.lattice.edge.context.StructuredDispatchEnforcer.EnforcementStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StructuredDispatchEnforcerTest {
    private val sourcePkg = "dev.lattice.edge.board"
    private val ts = 1_798_266_578_000L
    private val fullCommitSha = "24b683dded8484bbee4d9f391ba3fe6202ac94bb"
    private val fullTraceSha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    private fun validJson(
        schemaVersion: String = StructuredDispatchEnforcer.SCHEMA_VERSION,
        loopStage: String = "loop1_build",
        dagNode: String = "L1-BOARD-EGRESS",
        commitSha: String = fullCommitSha,
        parentTraceSha256: String = fullTraceSha256,
        verdict: String = "HOLD",
        maxRetries: String = "2",
        issuedTools: String = """["github:pull_request_read","desktop-commander:start_process"]""",
        agentRole: String = "S1_BUILDER",
        travelingSummary: String = "Verified base commit $fullCommitSha with zero out-of-fence edits.",
        winningStrategy: String = "a".repeat(45),
        leadGainingMove: String = "b".repeat(42),
        boldMove: String? = null,
        keyEntities: String = """["Alphav00/lattice-edge","PR-497"]""",
        winningMessages: String = """{"S1_BUILDER":"Preflight passed.","S4_AUDITOR":"Queued for Loop-2 audit."}""",
        extraTopLevel: String = "",
        includeSchemaVersion: Boolean = true,
    ): String {
        val versionLine = if (includeSchemaVersion) "\"schema_version\": \"$schemaVersion\"," else ""
        val boldLine = if (boldMove != null) "\"bold_move\": \"$boldMove\"," else ""
        val tail = if (extraTopLevel.isNotEmpty()) ",$extraTopLevel" else ""
        return """{
            $versionLine
            "loop_stage": "$loopStage",
            "dag_node": "$dagNode",
            "commit_sha": "$commitSha",
            "parent_trace_sha256": "$parentTraceSha256",
            "verdict": "$verdict",
            "max_retries": $maxRetries,
            "issued_tools": $issuedTools,
            "agent_role": "$agentRole",
            "traveling_summary": "$travelingSummary",
            "winning_strategy": "$winningStrategy",
            "lead_gaining_move": "$leadGainingMove",
            $boldLine
            "key_entities": $keyEntities,
            "winning_messages": $winningMessages$tail
        }""".trimIndent()
    }

    @Test
    fun valid_hold_payload_with_omitted_bold_move_decomposes_into_canonical_packets() {
        val result = StructuredDispatchEnforcer.inspectNotification(
            sourcePackage = sourcePkg,
            rawText = validJson(boldMove = null),
            receivedAtMs = ts,
        )

        assertTrue("Expected Valid but got $result", result is EnforcementResult.Valid)
        val valid = result as EnforcementResult.Valid
        assertEquals(EnforcementStatus.VALID, valid.status)
        assertNull(valid.payload.boldMove)
        assertEquals(2, valid.packets.size)
        assertEquals(listOf("S1_BUILDER", "S4_AUDITOR"), valid.packets.map { it.targetAgent })
    }

    @Test
    fun bold_move_accepts_1_to_1024_and_rejects_empty_too_long_or_invisible_unicode() {
        val r1 = StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(boldMove = "x"), ts)
        assertTrue("Expected bold_move len=1 valid", r1 is EnforcementResult.Valid)
        assertEquals("x", (r1 as EnforcementResult.Valid).payload.boldMove)

        val r1024 = StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(boldMove = "y".repeat(1024)), ts)
        assertTrue("Expected bold_move len=1024 valid", r1024 is EnforcementResult.Valid)

        val r1025 = StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(boldMove = "z".repeat(1025)), ts)
        assertTrue(r1025 is EnforcementResult.Invalid)
        assertTrue((r1025 as EnforcementResult.Invalid).violations.any {
            it.field == "bold_move" && it.code == StructuredDispatchEnforcer.INVALID_BOLD_MOVE_CODE
        })

        val rBlank = StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(boldMove = "   \t  "), ts)
        assertTrue(rBlank is EnforcementResult.Invalid)
        assertTrue((rBlank as EnforcementResult.Invalid).violations.any {
            it.field == "bold_move" && it.code == StructuredDispatchEnforcer.INVALID_BOLD_MOVE_CODE
        })

        val rZwsp = StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(boldMove = "ok\u200Bmove"), ts)
        assertTrue(rZwsp is EnforcementResult.Invalid)
        assertTrue((rZwsp as EnforcementResult.Invalid).violations.any {
            it.field == "bold_move" && it.code == StructuredDispatchEnforcer.INVALID_BOLD_MOVE_CODE
        })
    }

    @Test
    fun pass_verdict_requires_s4_auditor_or_human_authority_and_blocks_self_cert() {
        val passS4 = validJson(
            verdict = "PASS",
            agentRole = "S1_BUILDER",
            extraTopLevel = """"receipt_id":"rcpt-01","timestamp":"2026-12-26T22:00:00Z","auditor_id":"S4_AUDITOR"""",
        )
        assertTrue(StructuredDispatchEnforcer.inspectNotification(sourcePkg, passS4, ts) is EnforcementResult.Valid)

        val passHuman = validJson(
            verdict = "PASS",
            agentRole = "S1_BUILDER",
            extraTopLevel = """"receipt_id":"rcpt-02","timestamp":"2026-12-26T22:00:00Z","auditor_id":"HUMAN_AUTHORITY"""",
        )
        assertTrue(StructuredDispatchEnforcer.inspectNotification(sourcePkg, passHuman, ts) is EnforcementResult.Valid)

        val nonAuditor = validJson(
            verdict = "PASS",
            agentRole = "S1_BUILDER",
            extraTopLevel = """"receipt_id":"rcpt-03","timestamp":"2026-12-26T22:00:00Z","auditor_id":"S6_ORCHESTRATOR"""",
        )
        val rNonAud = StructuredDispatchEnforcer.inspectNotification(sourcePkg, nonAuditor, ts)
        assertTrue(rNonAud is EnforcementResult.Invalid)
        assertTrue((rNonAud as EnforcementResult.Invalid).violations.any {
            it.field == "auditor_id" && it.code == StructuredDispatchEnforcer.INVALID_PASS_AUDITOR_CODE
        })

        val selfCert = validJson(
            verdict = "PASS",
            agentRole = "S4_AUDITOR",
            extraTopLevel = """"receipt_id":"rcpt-04","timestamp":"2026-12-26T22:00:00Z","auditor_id":"S4_AUDITOR"""",
        )
        val rSelf = StructuredDispatchEnforcer.inspectNotification(sourcePkg, selfCert, ts)
        assertTrue(rSelf is EnforcementResult.Invalid)
        assertTrue((rSelf as EnforcementResult.Invalid).violations.any {
            it.field == "auditor_id" && it.code == StructuredDispatchEnforcer.SELF_CERTIFICATION_CODE
        })
    }

    @Test
    fun bare_legacy_seats_fail_closed_as_unknown_seat() {
        val bareOp = validJson(agentRole = "OPERATOR")
        val rOp = StructuredDispatchEnforcer.inspectNotification(sourcePkg, bareOp, ts)
        assertTrue(rOp is EnforcementResult.Invalid)
        assertTrue((rOp as EnforcementResult.Invalid).violations.any {
            it.field == "agent_role" && it.code == StructuredDispatchEnforcer.UNKNOWN_SEAT_CODE
        })

        val bareAgentA = validJson(winningMessages = """{"agent_a":"legacy key"}""")
        val rA = StructuredDispatchEnforcer.inspectNotification(sourcePkg, bareAgentA, ts)
        assertTrue(rA is EnforcementResult.Invalid)
        assertTrue((rA as EnforcementResult.Invalid).violations.any {
            it.field == "winning_messages.agent_a" && it.code == StructuredDispatchEnforcer.UNKNOWN_SEAT_CODE
        })
    }

    @Test
    fun missing_or_mismatched_schema_version_fails_closed_as_unknown_schema() {
        val wrong = validJson(schemaVersion = "agent-dispatch-contracts.v2.0")
        val rWrong = StructuredDispatchEnforcer.inspectNotification(sourcePkg, wrong, ts)
        assertTrue(rWrong is EnforcementResult.Invalid)
        assertTrue((rWrong as EnforcementResult.Invalid).violations.any {
            it.field == "schema_version" && it.code == StructuredDispatchEnforcer.UNKNOWN_SCHEMA_CODE
        })
    }

    @Test
    fun short_hashes_and_non_utc_timestamp_are_rejected() {
        val rSha = StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(commitSha = "24b683dd"), ts)
        assertTrue(rSha is EnforcementResult.Invalid)
        assertTrue((rSha as EnforcementResult.Invalid).violations.any { it.field == "commit_sha" })

        val rTrace = StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(parentTraceSha256 = "e3b0c442"), ts)
        assertTrue(rTrace is EnforcementResult.Invalid)
        assertTrue((rTrace as EnforcementResult.Invalid).violations.any { it.field == "parent_trace_sha256" })

        val nonUtc = validJson(
            verdict = "PASS",
            extraTopLevel = """"receipt_id":"rcpt-tz","timestamp":"2026-12-26T17:00:00-05:00","auditor_id":"S4_AUDITOR"""",
        )
        val rTz = StructuredDispatchEnforcer.inspectNotification(sourcePkg, nonUtc, ts)
        assertTrue(rTz is EnforcementResult.Invalid)
        assertTrue((rTz as EnforcementResult.Invalid).violations.any { it.field == "timestamp" })
    }

    @Test
    fun invisible_unicode_stripped_on_untrusted_wrapper_and_rejected_on_signed_payload() {
        val dirty = "\uFEFF\u200B" + validJson() + "\u200C\u200D"
        val rUntrusted = StructuredDispatchEnforcer.inspectNotification(sourcePkg, dirty, ts, isSignedPayload = false)
        assertTrue(rUntrusted is EnforcementResult.Valid)
        assertEquals(4, (rUntrusted as EnforcementResult.Valid).strippedUnicode.strippedCount)

        val rSigned = StructuredDispatchEnforcer.inspectNotification(sourcePkg, dirty, ts, isSignedPayload = true)
        assertTrue(rSigned is EnforcementResult.Invalid)
        assertTrue((rSigned as EnforcementResult.Invalid).violations.any { it.code == "SIGNED_PAYLOAD_INVISIBLE_UNICODE" })
    }

    @Test
    fun non_schema_text_is_ignored_and_truncated_json_is_malformed() {
        assertEquals(
            EnforcementStatus.IGNORED,
            StructuredDispatchEnforcer.inspectNotification(sourcePkg, "plain message", ts).status,
        )
        assertEquals(
            EnforcementStatus.MALFORMED,
            StructuredDispatchEnforcer.inspectNotification(sourcePkg, """{"schema_version":"agent-dispatch-contracts.v2.2","dag_node":"L1""", ts).status,
        )
    }

    @Test
    fun legacy_v21_gangster_style_move_and_object_key_entities_normalize_and_log() {
        val hits = mutableListOf<String>()
        val legacy = """{
            "schema_version": "agent-dispatch-contracts.v2.1",
            "loop_stage": "loop1_build",
            "dag_node": "L1-LEGACY",
            "commit_sha": "$fullCommitSha",
            "parent_trace_sha256": "$fullTraceSha256",
            "verdict": "HOLD",
            "max_retries": 2,
            "issued_tools": ["github:pull_request_read"],
            "agent_role": "S1_BUILDER",
            "traveling_summary": "Legacy transition test.",
            "winning_strategy": "${"a".repeat(45)}",
            "lead_gaining_move": "${"b".repeat(42)}",
            "gangster_style_move": "compact bold move",
            "key_entities": {"repo": "Alphav00/lattice-edge"},
            "winning_messages": {"S1_BUILDER": "Normalized cleanly."}
        }""".trimIndent()
        val result = StructuredDispatchEnforcer.inspectNotification(sourcePkg, legacy, ts, onLegacyHit = { hits += it })
        assertTrue("Expected Valid normalized v2.2, got $result", result is EnforcementResult.Valid)
        val valid = result as EnforcementResult.Valid
        assertEquals("compact bold move", valid.payload.boldMove)
        assertEquals(listOf("repo:Alphav00/lattice-edge"), valid.payload.keyEntities)
        assertNotNull(valid.payload.dagMetadata)
        assertTrue(hits.contains("schema_version:v2.1->v2.2"))
        assertTrue(hits.contains("field:gangster_style_move->bold_move"))
        assertTrue(hits.contains("type:key_entities:object->array"))
    }
}
