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
    private val fullCommitSha = "0d9b1d56e6c473469291b9ffb163892d91300236"
    private val fullTraceSha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    private fun validJson(
        schemaVersion: String = StructuredDispatchEnforcer.SCHEMA_VERSION,
        loopStage: String = "loop1_build",
        dagNode: String = "L1-SCHEMA-GATE",
        commitSha: String = fullCommitSha,
        parentTraceSha256: String = fullTraceSha256,
        verdict: String = "HOLD",
        maxRetries: String = "2",
        issuedTools: String = """["github:pull_request_read","github:create_pr"]""",
        agentRole: String = "S2_BUILDER",
        travelingSummary: String = "Verified base commit $fullCommitSha with zero out-of-fence edits.",
        winningStrategy: String = "a".repeat(45),
        leadGainingMove: String = "b".repeat(42),
        boldMove: String = "c".repeat(99),
        keyEntities: String = """["Alphav00/lattice-edge","PR-497"]""",
        winningMessages: String = """{"S2_BUILDER":"Preflight passed.","S4_AUDITOR":"Queued for Loop-2 audit."}""",
        extraTopLevel: String = "",
        includeSchemaVersion: Boolean = true,
    ): String {
        val versionLine = if (includeSchemaVersion) "\"schema_version\": \"$schemaVersion\"," else ""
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
            "bold_move": "$boldMove",
            "key_entities": $keyEntities,
            "winning_messages": $winningMessages$tail
        }""".trimIndent()
    }

    @Test
    fun valid_hold_payload_decomposes_into_typed_canonical_seat_packets() {
        val result = StructuredDispatchEnforcer.inspectNotification(
            sourcePackage = sourcePkg,
            rawText = validJson(),
            receivedAtMs = ts,
        )

        assertTrue("Expected Valid but got $result", result is EnforcementResult.Valid)
        val valid = result as EnforcementResult.Valid
        assertEquals(EnforcementStatus.VALID, valid.status)
        assertEquals(0, valid.strippedUnicode.strippedCount)
        assertNull(valid.payload.receiptId)
        assertNull(valid.payload.timestamp)
        assertNull(valid.payload.auditorId)

        assertEquals(2, valid.packets.size)
        assertEquals(listOf("S2_BUILDER", "S4_AUDITOR"), valid.packets.map { it.targetAgent })

        val expectedMessages = mapOf(
            "S2_BUILDER" to "Preflight passed.",
            "S4_AUDITOR" to "Queued for Loop-2 audit.",
        )
        for (packet in valid.packets) {
            assertEquals("S2_BUILDER", packet.agentRole)
            assertEquals(fullCommitSha, packet.commitSha)
            assertEquals(fullTraceSha256, packet.parentTraceSha256)
            assertEquals(listOf("github:pull_request_read", "github:create_pr"), packet.issuedTools)
            assertEquals(listOf("Alphav00/lattice-edge", "PR-497"), packet.keyEntities)
            assertEquals(expectedMessages[packet.targetAgent], packet.winningMessage)
            assertEquals(sourcePkg, packet.sourcePackage)
            assertEquals(ts, packet.receivedAtMs)
        }
    }

    @Test
    fun valid_sealed_pass_in_fenced_markdown_succeeds_with_independent_auditor() {
        val passFields = """"receipt_id":"rcpt-497-01","timestamp":"2026-12-26T19:30:00Z","auditor_id":"S4_AUDITOR""""
        val wrapped = "Sealed handoff:\n```json\n${validJson(loopStage = "loop2_audit", dagNode = "L2-AUDIT-SEAL", verdict = "PASS", extraTopLevel = passFields)}\n```\nDone."

        val result = StructuredDispatchEnforcer.inspectNotification(sourcePkg, wrapped, ts)
        assertTrue("Expected Valid but got $result", result is EnforcementResult.Valid)
        val valid = result as EnforcementResult.Valid
        assertEquals("PASS", valid.payload.verdict)
        assertEquals("rcpt-497-01", valid.payload.receiptId)
        assertEquals("2026-12-26T19:30:00Z", valid.payload.timestamp)
        assertEquals("S4_AUDITOR", valid.payload.auditorId)
        assertNotNull(valid.payload.dagMetadata)
    }

    @Test
    fun missing_or_mismatched_schema_version_fails_closed_as_unknown_schema() {
        val missing = validJson(includeSchemaVersion = false)
        val rMissing = StructuredDispatchEnforcer.inspectNotification(sourcePkg, missing, ts)
        assertTrue(rMissing is EnforcementResult.Invalid)
        assertTrue((rMissing as EnforcementResult.Invalid).violations.any {
            it.field == "schema_version" && it.code == StructuredDispatchEnforcer.UNKNOWN_SCHEMA_CODE
        })

        val wrong = validJson(schemaVersion = "agent-dispatch-contracts.v2.0")
        val rWrong = StructuredDispatchEnforcer.inspectNotification(sourcePkg, wrong, ts)
        assertTrue(rWrong is EnforcementResult.Invalid)
        assertTrue((rWrong as EnforcementResult.Invalid).violations.any {
            it.field == "schema_version" && it.code == StructuredDispatchEnforcer.UNKNOWN_SCHEMA_CODE
        })
    }

    @Test
    fun short_commit_sha_and_short_parent_trace_sha256_are_rejected() {
        val r1 = StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(commitSha = "0d9b1d56"), ts)
        assertTrue(r1 is EnforcementResult.Invalid)
        assertTrue((r1 as EnforcementResult.Invalid).violations.any { it.field == "commit_sha" })

        val r2 = StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(parentTraceSha256 = "e3b0c44298fc1c14"), ts)
        assertTrue(r2 is EnforcementResult.Invalid)
        assertTrue((r2 as EnforcementResult.Invalid).violations.any { it.field == "parent_trace_sha256" })
    }

    @Test
    fun pass_verdict_blocks_self_certification_and_missing_receipt_fields() {
        val selfCert = validJson(
            verdict = "PASS",
            agentRole = "S2_BUILDER",
            extraTopLevel = """"receipt_id":"rcpt-self","timestamp":"2026-12-26T19:30:00Z","auditor_id":"S2_BUILDER"""",
        )
        val rSelf = StructuredDispatchEnforcer.inspectNotification(sourcePkg, selfCert, ts)
        assertTrue(rSelf is EnforcementResult.Invalid)
        assertTrue((rSelf as EnforcementResult.Invalid).violations.any {
            it.field == "auditor_id" && it.code == StructuredDispatchEnforcer.SELF_CERTIFICATION_CODE
        })

        val missingReceipt = validJson(verdict = "PASS")
        val rMissing = StructuredDispatchEnforcer.inspectNotification(sourcePkg, missingReceipt, ts)
        assertTrue(rMissing is EnforcementResult.Invalid)
        val fields = (rMissing as EnforcementResult.Invalid).violations.map { it.field }.toSet()
        assertTrue("receipt_id" in fields)
        assertTrue("timestamp" in fields)
        assertTrue("auditor_id" in fields)
    }

    @Test
    fun non_utc_timestamp_is_rejected() {
        val nonUtc = validJson(
            verdict = "PASS",
            extraTopLevel = """"receipt_id":"rcpt-tz","timestamp":"2026-12-26T14:30:00-05:00","auditor_id":"S4_AUDITOR"""",
        )
        val result = StructuredDispatchEnforcer.inspectNotification(sourcePkg, nonUtc, ts)
        assertTrue(result is EnforcementResult.Invalid)
        assertTrue((result as EnforcementResult.Invalid).violations.any { it.field == "timestamp" })
    }

    @Test
    fun anonymous_agent_key_and_free_text_agent_role_are_rejected() {
        val anon = validJson(winningMessages = """{"agent_z":"Unknown key payload."}""")
        val rAnon = StructuredDispatchEnforcer.inspectNotification(sourcePkg, anon, ts)
        assertTrue(rAnon is EnforcementResult.Invalid)
        assertTrue((rAnon as EnforcementResult.Invalid).violations.any { it.field == "winning_messages.agent_z" })

        val freeRole = validJson(agentRole = "Builder (fenced branch)")
        val rRole = StructuredDispatchEnforcer.inspectNotification(sourcePkg, freeRole, ts)
        assertTrue(rRole is EnforcementResult.Invalid)
        assertTrue((rRole as EnforcementResult.Invalid).violations.any { it.field == "agent_role" })
    }

    @Test
    fun extra_root_key_is_rejected_under_additional_properties_false() {
        val extra = validJson(extraTopLevel = "\"parent_hash\":\"sha256:legacy\"")
        val result = StructuredDispatchEnforcer.inspectNotification(sourcePkg, extra, ts)
        assertTrue(result is EnforcementResult.Invalid)
        assertTrue((result as EnforcementResult.Invalid).violations.any { it.field == "parent_hash" })
    }

    @Test
    fun whitespace_bypasses_are_rejected_across_contract_fields() {
        val blankFields = validJson(
            dagNode = "   ",
            issuedTools = """["   "]""",
            keyEntities = """["\t\n"]""",
            travelingSummary = "   \t  ",
            winningMessages = """{"S2_BUILDER":"   "}""",
        )
        val result = StructuredDispatchEnforcer.inspectNotification(sourcePkg, blankFields, ts)
        assertTrue(result is EnforcementResult.Invalid)
        val fields = (result as EnforcementResult.Invalid).violations.map { it.field }.toSet()
        assertTrue("dag_node" in fields)
        assertTrue("issued_tools[0]" in fields)
        assertTrue("key_entities[0]" in fields)
        assertTrue("traveling_summary" in fields)
        assertTrue("winning_messages.S2_BUILDER" in fields)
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
        val failGs = StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(boldMove = "c".repeat(98)), ts)
        assertTrue(failGs is EnforcementResult.Invalid)
        assertTrue((failGs as EnforcementResult.Invalid).violations.any { it.field == "bold_move" })
        assertTrue(StructuredDispatchEnforcer.inspectNotification(sourcePkg, validJson(boldMove = "c".repeat(99)), ts) is EnforcementResult.Valid)
    }

    @Test
    fun duplicate_issued_tools_and_key_entities_are_rejected() {
        val dupTools = validJson(issuedTools = """["git"," git "]""")
        val rTools = StructuredDispatchEnforcer.inspectNotification(sourcePkg, dupTools, ts)
        assertTrue(rTools is EnforcementResult.Invalid)
        assertTrue((rTools as EnforcementResult.Invalid).violations.any { it.field == "issued_tools[1]" })

        val dupEntities = validJson(keyEntities = """["PR-497","PR-497"]""")
        val rEntities = StructuredDispatchEnforcer.inspectNotification(sourcePkg, dupEntities, ts)
        assertTrue(rEntities is EnforcementResult.Invalid)
        assertTrue((rEntities as EnforcementResult.Invalid).violations.any { it.field == "key_entities[1]" })

        val objectEntities = validJson(keyEntities = """{"repo":"Alphav00/lattice-edge"}""")
        val hits = mutableListOf<String>()
        val rObj = StructuredDispatchEnforcer.inspectNotification(sourcePkg, objectEntities, ts, onLegacyHit = { hits += it })
        assertTrue("Expected dual-validation normalization for legacy key_entities object", rObj is EnforcementResult.Valid)
        val validObj = rObj as EnforcementResult.Valid
        assertEquals(listOf("repo:Alphav00/lattice-edge"), validObj.payload.keyEntities)
        assertTrue(validObj.legacyHits.contains("type:key_entities:object->array"))
        assertTrue(hits.contains("type:key_entities:object->array"))
    }

    @Test
    fun invisible_unicode_is_stripped_on_untrusted_text_and_fails_closed_on_signed_payloads() {
        val dirty = "\uFEFF\u200B" + validJson() + "\u200C\u200D"
        val result = StructuredDispatchEnforcer.inspectNotification(sourcePkg, dirty, ts, isSignedPayload = false)
        assertTrue("Expected Valid after hygiene strip but got $result", result is EnforcementResult.Valid)
        val valid = result as EnforcementResult.Valid
        assertEquals(4, valid.strippedUnicode.strippedCount)
        assertEquals(listOf("U+FEFF", "U+200B", "U+200C", "U+200D"), valid.strippedUnicode.codePoints)
        assertEquals(4, valid.packets.first().strippedUnicode.strippedCount)

        val signedResult = StructuredDispatchEnforcer.inspectNotification(sourcePkg, dirty, ts, isSignedPayload = true)
        assertTrue("Expected Invalid on signed invisible Unicode", signedResult is EnforcementResult.Invalid)
        val invalid = signedResult as EnforcementResult.Invalid
        assertEquals(4, invalid.strippedUnicode.strippedCount)
        assertTrue(invalid.violations.any { it.code == "SIGNED_PAYLOAD_INVISIBLE_UNICODE" })
    }

    @Test
    fun non_schema_text_is_ignored_and_truncated_json_is_malformed() {
        val ignored = StructuredDispatchEnforcer.inspectNotification(sourcePkg, "Build finished with 0 warnings.", ts)
        assertEquals(EnforcementStatus.IGNORED, ignored.status)

        val malformed = StructuredDispatchEnforcer.inspectNotification(sourcePkg, """{"schema_version":"agent-dispatch-contracts.v2.2","dag_node":"L1""", ts)
        assertEquals(EnforcementStatus.MALFORMED, malformed.status)
    }

    @Test
    fun legacy_v21_payload_emits_normalized_v22_and_logs_every_legacy_hit() {
        val loggedHits = mutableListOf<String>()
        val legacyPayload = """{
            "schema_version": "agent-dispatch-contracts.v2.1",
            "loop_stage": "loop1_build",
            "dag_node": "L1-LEGACY-MIGRATE",
            "commit_sha": "$fullCommitSha",
            "parent_trace_sha256": "$fullTraceSha256",
            "verdict": "HOLD",
            "max_retries": 2,
            "issued_tools": ["github:pull_request_read"],
            "agent_role": "S2_BUILDER",
            "traveling_summary": "Transition cycle legacy payload.",
            "winning_strategy": "${"a".repeat(45)}",
            "lead_gaining_move": "${"b".repeat(42)}",
            "gangster_style_move": "${"c".repeat(99)}",
            "key_entities": {"repo": "Alphav00/lattice-edge", "pr": "497"},
            "winning_messages": {"agent_a": "Architect note", "agent_b": "Builder note", "agent_c": "Auditor note"}
        }""".trimIndent()

        val result = StructuredDispatchEnforcer.inspectNotification(
            sourcePackage = sourcePkg,
            rawText = legacyPayload,
            receivedAtMs = ts,
            onLegacyHit = { loggedHits += it },
        )
        assertTrue("Expected Valid normalized v2.2 result, got $result", result is EnforcementResult.Valid)
        val valid = result as EnforcementResult.Valid
        assertEquals(StructuredDispatchEnforcer.SCHEMA_VERSION, valid.payload.schemaVersion)
        assertEquals("c".repeat(99), valid.payload.boldMove)
        assertEquals(listOf("repo:Alphav00/lattice-edge", "pr:497"), valid.payload.keyEntities)
        assertEquals(setOf("S1_ARCHITECT", "S2_BUILDER", "S4_AUDITOR"), valid.payload.winningMessages.keys)
        assertTrue(valid.legacyHits.contains("schema_version:v2.1->v2.2"))
        assertTrue(valid.legacyHits.contains("field:gangster_style_move->bold_move"))
        assertTrue(valid.legacyHits.contains("type:key_entities:object->array"))
        assertTrue(valid.legacyHits.contains("keys:winning_messages:agent_a->S1_ARCHITECT"))
        assertTrue(valid.legacyHits.contains("keys:winning_messages:agent_b->S2_BUILDER"))
        assertTrue(valid.legacyHits.contains("keys:winning_messages:agent_c->S4_AUDITOR"))
        assertEquals(valid.legacyHits, loggedHits)
    }
}
