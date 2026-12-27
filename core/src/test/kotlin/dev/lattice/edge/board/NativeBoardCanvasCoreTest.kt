package dev.lattice.edge.board

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeBoardCanvasCoreTest {
    private val validLink1 = ChainLink(
        receiptId = "rcpt_S1_BUILDER_001_0123456789ab",
        payloadVerdict = "PASS",
    )
    private val validLink2 = ChainLink(
        receiptId = "rcpt_S4_AUDITOR_002_abcdef012345",
        payloadVerdict = "PASS",
        verifiedReceiptId = validLink1.receiptId,
    )
    private val validEdge = ChainEdge(
        id = "e1",
        src = "S1_BUILDER",
        dst = "S4_AUDITOR",
        kind = EdgeKind.AUDIT,
        taint = EdgeTaint.CLEAN,
        status = EdgeStatus.VERIFIED,
    )

    @Test fun ring_buffer_enforces_1_mib_cap_and_fifo_eviction() {
        val ring = TelemetryRingBuffer(maxBytes = 1_048_576)
        val chunk = 262_144 // 256 KiB
        repeat(5) { i ->
            assertTrue(ring.add(TelemetrySample(i.toLong(), frameMs = 10.0 + i, payloadBytes = chunk)))
        }
        assertEquals(4, ring.size)
        assertEquals(1_048_576, ring.usedBytes)
        assertEquals(1L, ring.snapshot().first().timestampMs)
        assertFalse(ring.add(TelemetrySample(99L, frameMs = 5.0, payloadBytes = 1_048_577)))
    }

    @Test fun bug2_braf_budget_is_18ms_with_p99_and_jitter() {
        val ring = TelemetryRingBuffer()
        (1..100).forEach { i ->
            ring.add(TelemetrySample(i.toLong(), frameMs = if (i <= 99) 12.0 else 17.5, payloadBytes = 64))
        }
        val m = ring.metrics()
        assertEquals(18.0, m.budgetMs, 0.0)
        assertEquals(12.0, m.p50Ms, 0.0)
        assertEquals(12.0, m.p99Ms, 0.0)
        assertEquals(17.5, m.maxMs, 0.0)
        assertTrue(m.jitterMs > 0.0)
        assertTrue(m.withinBudget)
    }

    @Test fun bug3_open_nv_enforces_strict_allowlist() {
        assertNotNull(openNvAllowed("nv_mb_01"))
        assertNotNull(openNvAllowed("nv_mb_02"))
        assertNotNull(openNvAllowed("nv_mb_03"))
        assertNotNull(openNvAllowed("nv_mb_04"))
        assertNull(openNvAllowed("nv_mb_05"))
        assertNull(openNvAllowed("../nv_mb_01"))
        assertNull(openNvAllowed(""))
        assertNull(openNvAllowed(null))
    }

    @Test fun bug4_in_chain_requires_exact_pass_verdict() {
        assertTrue(inChainPass(validLink1))
        assertFalse(inChainPass(validLink1.copy(payloadVerdict = "HOLD")))
        assertFalse(inChainPass(validLink1.copy(payloadVerdict = "pass")))
        assertFalse(inChainPass(null))
    }

    @Test fun bug5_check_chain_validates_receipt_prefix_anchor_and_loops() {
        val ok = checkChain(listOf(validLink1, validLink2), listOf(validEdge))
        assertTrue(ok.valid)
        assertEquals("TAMPER_EVIDENT_LOCAL_ONLY", ok.hashLabel)
        assertEquals("ED25519_ROADMAP", ok.signatureStatus)

        val badPrefix = checkChain(listOf(validLink1.copy(receiptId = "bad-id")), emptyList())
        assertFalse(badPrefix.valid)
        assertTrue(badPrefix.errors.any { it.startsWith("invalid_receipt_id:") })

        val badAnchor = checkChain(
            listOf(validLink2.copy(verifiedReceiptId = "rcpt_S1_BUILDER_999_ffffffffffff")),
            emptyList(),
        )
        assertFalse(badAnchor.valid)
        assertTrue(badAnchor.errors.any { it.startsWith("missing_verified_receipt_id_anchor:") })

        val badLoop = checkChain(
            listOf(validLink1),
            listOf(validEdge.copy(id = "loop1", kind = EdgeKind.LOOP, src = "")),
        )
        assertFalse(badLoop.valid)
        assertTrue(badLoop.errors.any { it.startsWith("loop_edge_missing_src_dst:") })
    }

    @Test fun bug7_open_audit_does_not_mark_pending_thermal_teal() {
        assertEquals(AuditTone.AMBER, auditBadgeTone("FPS_OK_THERMAL_PENDING_ADB"))
        assertEquals(AuditTone.TEAL, auditBadgeTone("PASS"))
        assertEquals(AuditTone.RED, auditBadgeTone("FAIL_CLOSED"))
    }

    @Test fun bug8_run_probe_restores_view_and_detects_legend_overlap() {
        val recovered = runProbeSafely("canvas") { throw IllegalStateException("adb offline") }
        assertFalse(recovered.ok)
        assertEquals("canvas", recovered.view)
        assertEquals("adb offline", recovered.error)

        assertTrue(legendBarOverlaps(legendEndPx = 100, barStartPx = 104, minGapPx = 8))
        assertFalse(legendBarOverlaps(legendEndPx = 100, barStartPx = 112, minGapPx = 8))
    }

    @Test fun bug1_ft9_covers_10_negative_cases() {
        val negatives: List<() -> Boolean> = listOf(
            { openNvAllowed("nv_mb_00") == null },
            { openNvAllowed("nv_mb_05") == null },
            { openNvAllowed("constructor") == null },
            { !inChainPass(validLink1.copy(payloadVerdict = "HOLD")) },
            { !inChainPass(validLink1.copy(payloadVerdict = "NEEDS_FIXES")) },
            { !checkChain(listOf(validLink1.copy(receiptId = "rcpt_bad")), emptyList()).valid },
            { !checkChain(listOf(validLink1, validLink1), emptyList()).valid },
            { !checkChain(listOf(validLink2), emptyList()).valid },
            { !checkChain(emptyList(), listOf(validEdge.copy(kind = EdgeKind.LOOP, dst = " "))).valid },
            { auditBadgeTone("FPS_OK_THERMAL_PENDING_ADB") != AuditTone.TEAL },
        )
        assertEquals(NativeBoardCanvasSpec.NEGATIVE_TEST_COUNT, negatives.size)
        negatives.forEachIndexed { idx, check ->
            assertTrue("Negative test #${idx + 1} failed", check())
        }
    }

    @Test fun all_nc1_through_nc15_gates_pass() {
        val ring = TelemetryRingBuffer()
        ring.add(TelemetrySample(1L, frameMs = 11.2, payloadBytes = 128))
        val gates = evaluateNativeCanvasGates(
            fontSizesSp = NativeBoardCanvasSpec.BOARD_FONT_RULES_SP,
            touchTargetsDp = listOf(48, 48, 56),
            ringBuffer = ring,
            chainLinks = listOf(validLink1, validLink2),
            chainEdges = listOf(validEdge),
            webViewCount = 0,
            rawDpLiterals = 0,
            roomEdits = 0,
            newGradleDeps = 0,
        )
        assertEquals(15, gates.size)
        assertTrue(gates.all { it.passed })
    }

    @Test fun ring_buffer_version_flow_tracks_add_and_clear() {
        val ring = TelemetryRingBuffer()
        assertEquals(0L, ring.versionFlow.value)
        assertEquals(0L, ring.version)
        assertTrue(ring.add(TelemetrySample(10L, frameMs = 8.5, payloadBytes = 64)))
        assertEquals(1L, ring.versionFlow.value)
        assertEquals(1L, ring.version)
        ring.clear()
        assertEquals(2L, ring.versionFlow.value)
        assertEquals(2L, ring.version)
    }

    @Test fun board_font_rules_meet_nc3_count_and_12sp_floor() {
        val rules = NativeBoardCanvasSpec.BOARD_FONT_RULES_SP
        assertTrue(rules.size >= NativeBoardCanvasSpec.FONT_RULE_COUNT)
        assertTrue(rules.all { it >= NativeBoardCanvasSpec.MIN_FONT_SP })
    }
}
