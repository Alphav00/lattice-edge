package dev.lattice.edge.runner.contract

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardGraphValidatorTest {
    private val shaA = "0".repeat(64)
    private val shaB = "1".repeat(64)
    private val shaC = "2".repeat(64)
    private val shaD = "3".repeat(64)

    @Test
    fun validWorkOrderDecisionWebpageChainPasses() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "board_demo_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner Seat", "enabled": true },
                "builder": { "role": "builder", "label": "Builder Seat", "enabled": true }
              },
              "budget": {
                "max_nodes": 8,
                "max_edges": 12,
                "max_total_iterations": 5,
                "max_wall_time_ms": 60000
              },
              "nodes": [
                { "id": "start", "type": "START", "seat": "planner", "artifact_in": "NONE", "artifact_out": "NONE", "receipt_id": "rcpt_start_01" },
                { "id": "wo", "type": "WORK_ORDER_GEN", "seat": "planner", "artifact_in": "NONE", "artifact_out": "WORK_ORDER", "receipt_id": "rcpt_wo_0001" },
                { "id": "dec", "type": "DECIDE", "seat": "planner", "artifact_in": "WORK_ORDER", "artifact_out": "DECISION", "receipt_id": "rcpt_dec_001" },
                { "id": "web", "type": "BUILD_WEBPAGE", "seat": "builder", "artifact_in": "DECISION", "artifact_out": "WEBPAGE", "receipt_id": "rcpt_web_001" }
              ],
              "edges": [
                { "id": "e1", "from": "start", "to": "wo", "artifact_type": "NONE" },
                { "id": "e2", "from": "wo", "to": "dec", "artifact_type": "WORK_ORDER" },
                { "id": "e3", "from": "dec", "to": "web", "artifact_type": "DECISION" }
              ],
              "artifacts": [
                { "id": "art_wo_1", "type": "WORK_ORDER", "producer_node_id": "wo", "receipt_id": "rcpt_wo_0001" },
                { "id": "art_dec_1", "type": "DECISION", "producer_node_id": "dec", "receipt_id": "rcpt_dec_001" },
                { "id": "art_web_1", "type": "WEBPAGE", "producer_node_id": "web", "receipt_id": "rcpt_web_001" }
              ],
              "receipts": [
                { "id": "rcpt_start_01", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "2026-12-23T23:14:00Z" },
                { "id": "rcpt_wo_0001", "producer_seat": "planner", "sha256": "$shaB", "recorded_at_iso": "2026-12-23T23:14:01Z" },
                { "id": "rcpt_dec_001", "producer_seat": "planner", "sha256": "$shaC", "recorded_at_iso": "2026-12-23T23:14:02Z" },
                { "id": "rcpt_web_001", "producer_seat": "builder", "sha256": "$shaD", "recorded_at_iso": "2026-12-23T23:14:03Z" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertTrue("Expected valid graph, got issues: ${result.issues}", result.isValid)
    }

    @Test
    fun adversarialCycleWithoutDeclaredLoopEdgeIsRejected() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "adv_cycle_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": true }
              },
              "budget": { "max_nodes": 4, "max_edges": 4, "max_total_iterations": 3, "max_wall_time_ms": 10000 },
              "nodes": [
                { "id": "a", "type": "DECIDE", "seat": "planner", "artifact_in": "WORK_ORDER", "artifact_out": "DECISION", "receipt_id": "rcpt_node_a1" },
                { "id": "b", "type": "WORK_ORDER_GEN", "seat": "planner", "artifact_in": "DECISION", "artifact_out": "WORK_ORDER", "receipt_id": "rcpt_node_b1" }
              ],
              "edges": [
                { "id": "e1", "from": "a", "to": "b", "artifact_type": "DECISION" },
                { "id": "e2", "from": "b", "to": "a", "artifact_type": "WORK_ORDER" }
              ],
              "artifacts": [],
              "receipts": [
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "2026-12-23T23:14:00Z" },
                { "id": "rcpt_node_b1", "producer_seat": "planner", "sha256": "$shaB", "recorded_at_iso": "2026-12-23T23:14:01Z" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "UNDECLARED_CYCLE" })
    }

    @Test
    fun cycleWithDeclaredLoopEdgePasses() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "valid_loop_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": true }
              },
              "budget": { "max_nodes": 4, "max_edges": 4, "max_total_iterations": 3, "max_wall_time_ms": 10000 },
              "nodes": [
                { "id": "a", "type": "DECIDE", "seat": "planner", "artifact_in": "WORK_ORDER", "artifact_out": "DECISION", "receipt_id": "rcpt_node_a1" },
                { "id": "b", "type": "WORK_ORDER_GEN", "seat": "planner", "artifact_in": "DECISION", "artifact_out": "WORK_ORDER", "receipt_id": "rcpt_node_b1" }
              ],
              "edges": [
                {
                  "id": "e_loop",
                  "from": "a",
                  "to": "b",
                  "artifact_type": "DECISION",
                  "loop": {
                    "label": "revise_work_order",
                    "max_iterations": 2,
                    "termination_condition": "decision.approved == true"
                  }
                },
                { "id": "e_fwd", "from": "b", "to": "a", "artifact_type": "WORK_ORDER" }
              ],
              "artifacts": [],
              "receipts": [
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "2026-12-23T23:14:00Z" },
                { "id": "rcpt_node_b1", "producer_seat": "planner", "sha256": "$shaB", "recorded_at_iso": "2026-12-23T23:14:01Z" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertTrue("Expected valid declared-loop graph, got issues: ${result.issues}", result.isValid)
    }

    @Test
    fun adversarialDanglingEndpointIsRejected() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "adv_dangling_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": true }
              },
              "budget": { "max_nodes": 4, "max_edges": 4, "max_total_iterations": 3, "max_wall_time_ms": 10000 },
              "nodes": [
                { "id": "a", "type": "START", "seat": "planner", "artifact_in": "NONE", "artifact_out": "NONE", "receipt_id": "rcpt_node_a1" }
              ],
              "edges": [
                { "id": "e1", "from": "a", "to": "ghost", "artifact_type": "NONE" }
              ],
              "artifacts": [],
              "receipts": [
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "2026-12-23T23:14:00Z" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "DANGLING_EDGE_ENDPOINT" })
    }

    @Test
    fun adversarialUnknownKeyIsRejected() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "adv_unknown_01",
              "surprise": true,
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": true }
              },
              "budget": { "max_nodes": 4, "max_edges": 4, "max_total_iterations": 3, "max_wall_time_ms": 10000 },
              "nodes": [
                { "id": "a", "type": "START", "seat": "planner", "artifact_in": "NONE", "artifact_out": "NONE", "receipt_id": "rcpt_node_a1" }
              ],
              "edges": [],
              "artifacts": [],
              "receipts": [
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "2026-12-23T23:14:00Z" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "UNKNOWN_KEY" && it.path == "$.surprise" })
    }

    @Test
    fun adversarialDuplicateNodeIdIsRejected() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "adv_dup_node_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": true }
              },
              "budget": { "max_nodes": 4, "max_edges": 4, "max_total_iterations": 3, "max_wall_time_ms": 10000 },
              "nodes": [
                { "id": "a", "type": "START", "seat": "planner", "artifact_in": "NONE", "artifact_out": "NONE", "receipt_id": "rcpt_node_a1" },
                { "id": "a", "type": "WORK_ORDER_GEN", "seat": "planner", "artifact_in": "NONE", "artifact_out": "WORK_ORDER", "receipt_id": "rcpt_node_a2" }
              ],
              "edges": [],
              "artifacts": [],
              "receipts": [
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "2026-12-23T23:14:00Z" },
                { "id": "rcpt_node_a2", "producer_seat": "planner", "sha256": "$shaB", "recorded_at_iso": "2026-12-23T23:14:01Z" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "DUPLICATE_NODE_ID" })
    }

    @Test
    fun illegalStateTransitionIsRejected() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "adv_jump_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": true }
              },
              "budget": { "max_nodes": 4, "max_edges": 4, "max_total_iterations": 3, "max_wall_time_ms": 10000 },
              "nodes": [
                { "id": "s", "type": "START", "seat": "planner", "artifact_in": "NONE", "artifact_out": "NONE", "receipt_id": "rcpt_node_s1" },
                { "id": "w", "type": "BUILD_WEBPAGE", "seat": "planner", "artifact_in": "DECISION", "artifact_out": "WEBPAGE", "receipt_id": "rcpt_node_w1" }
              ],
              "edges": [
                { "id": "e1", "from": "s", "to": "w", "artifact_type": "NONE" }
              ],
              "artifacts": [],
              "receipts": [
                { "id": "rcpt_node_s1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "2026-12-23T23:14:00Z" },
                { "id": "rcpt_node_w1", "producer_seat": "planner", "sha256": "$shaB", "recorded_at_iso": "2026-12-23T23:14:01Z" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "ILLEGAL_STATE_TRANSITION" })
    }

    @Test
    fun missingReceiptDisabledSeatAndBudgetOverflowAreRejected() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "adv_gov_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": false }
              },
              "budget": { "max_nodes": 1, "max_edges": 0, "max_total_iterations": 1, "max_wall_time_ms": 10000 },
              "nodes": [
                { "id": "s", "type": "START", "seat": "planner", "artifact_in": "NONE", "artifact_out": "NONE", "receipt_id": "rcpt_missing_1" },
                { "id": "wo", "type": "WORK_ORDER_GEN", "seat": "ghost_seat", "artifact_in": "NONE", "artifact_out": "WORK_ORDER", "receipt_id": "rcpt_wo_0001" }
              ],
              "edges": [],
              "artifacts": [],
              "receipts": [
                { "id": "rcpt_wo_0001", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "2026-12-23T23:14:00Z" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        val codes = result.issues.map { it.code }.toSet()
        assertTrue("Expected BUDGET_MAX_NODES_EXCEEDED in $codes", "BUDGET_MAX_NODES_EXCEEDED" in codes)
        assertTrue("Expected DISABLED_SEAT in $codes", "DISABLED_SEAT" in codes)
        assertTrue("Expected MISSING_RECEIPT in $codes", "MISSING_RECEIPT" in codes)
        assertTrue("Expected UNKNOWN_SEAT in $codes", "UNKNOWN_SEAT" in codes)
        assertTrue("Expected RECEIPT_SEAT_MISMATCH in $codes", "RECEIPT_SEAT_MISMATCH" in codes)
    }
}
