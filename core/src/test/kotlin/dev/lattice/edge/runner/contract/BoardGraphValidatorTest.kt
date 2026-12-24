package dev.lattice.edge.runner.contract

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardGraphValidatorTest {
    private val shaA = "0".repeat(64)
    private val shaB = "1".repeat(64)
    private val shaC = "2".repeat(64)
    private val shaD = "3".repeat(64)
    private val tsA = "2026-12-23T23:14:00Z"
    private val tsB = "2026-12-23T23:14:01Z"
    private val tsC = "2026-12-23T23:14:02Z"
    private val tsD = "2026-12-23T23:14:03Z"

    private fun validMinimalStartGraph(
        maxNodes: Int = 4,
        maxEdges: Int = 4,
        maxTotalIterations: Int = 3,
        maxWallTimeMs: Long = 10_000L,
        seatEnabled: Boolean = true,
        nodeSeat: String = "planner",
        receiptSeat: String = "planner",
        nodeReceiptId: String = "rcpt_node_a1",
        receiptId: String = "rcpt_node_a1",
        recordedAt: String = tsA,
        seatLabel: String = "Planner",
    ): String = """
        {
          "schema_version": "0.1.0",
          "graph_id": "minimal_01",
          "seats": {
            "planner": { "role": "planner", "label": "$seatLabel", "enabled": $seatEnabled }
          },
          "budget": {
            "max_nodes": $maxNodes,
            "max_edges": $maxEdges,
            "max_total_iterations": $maxTotalIterations,
            "max_wall_time_ms": $maxWallTimeMs
          },
          "nodes": [
            { "id": "a", "type": "START", "seat": "$nodeSeat", "artifact_in": "NONE", "artifact_out": "NONE", "receipt_id": "$nodeReceiptId" }
          ],
          "edges": [],
          "artifacts": [],
          "receipts": [
            { "id": "$receiptId", "producer_seat": "$receiptSeat", "sha256": "$shaA", "recorded_at_iso": "$recordedAt" }
          ]
        }
    """.trimIndent()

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
                { "id": "rcpt_start_01", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" },
                { "id": "rcpt_wo_0001", "producer_seat": "planner", "sha256": "$shaB", "recorded_at_iso": "$tsB" },
                { "id": "rcpt_dec_001", "producer_seat": "planner", "sha256": "$shaC", "recorded_at_iso": "$tsC" },
                { "id": "rcpt_web_001", "producer_seat": "builder", "sha256": "$shaD", "recorded_at_iso": "$tsD" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertTrue("Expected valid graph, got issues: ${result.issues}", result.isValid)
    }

    @Test
    fun payloadExceedingSizeCapIsRejected() {
        val oversized = " ".repeat(BoardArtifactContract.MAX_PAYLOAD_BYTES + 1)
        val result = BoardGraphValidator.validateJson(oversized)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "PAYLOAD_TOO_LARGE" })
    }

    @Test
    fun budgetAtHardCeilingsPasses() {
        val payload = validMinimalStartGraph(
            maxNodes = BoardArtifactContract.MAX_NODES_CEILING,
            maxEdges = BoardArtifactContract.MAX_EDGES_CEILING,
            maxTotalIterations = BoardArtifactContract.MAX_TOTAL_ITERATIONS_CEILING,
            maxWallTimeMs = BoardArtifactContract.MAX_WALL_TIME_MS_CEILING,
        )
        val result = BoardGraphValidator.validateJson(payload)
        assertTrue("Expected valid graph at hard ceilings, got issues: ${result.issues}", result.isValid)
    }

    @Test
    fun budgetAboveMaxNodesCeilingIsRejected() {
        val result = BoardGraphValidator.validateJson(validMinimalStartGraph(maxNodes = BoardArtifactContract.MAX_NODES_CEILING + 1))
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "OUT_OF_RANGE" && it.path == "$.budget.max_nodes" })
    }

    @Test
    fun budgetAboveMaxEdgesCeilingIsRejected() {
        val result = BoardGraphValidator.validateJson(validMinimalStartGraph(maxEdges = BoardArtifactContract.MAX_EDGES_CEILING + 1))
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "OUT_OF_RANGE" && it.path == "$.budget.max_edges" })
    }

    @Test
    fun budgetAboveMaxTotalIterationsCeilingIsRejected() {
        val result = BoardGraphValidator.validateJson(
            validMinimalStartGraph(maxTotalIterations = BoardArtifactContract.MAX_TOTAL_ITERATIONS_CEILING + 1),
        )
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "OUT_OF_RANGE" && it.path == "$.budget.max_total_iterations" })
    }

    @Test
    fun budgetAboveMaxWallTimeCeilingIsRejected() {
        val result = BoardGraphValidator.validateJson(
            validMinimalStartGraph(maxWallTimeMs = BoardArtifactContract.MAX_WALL_TIME_MS_CEILING + 1L),
        )
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "OUT_OF_RANGE" && it.path == "$.budget.max_wall_time_ms" })
    }

    @Test
    fun runtimeWallTimeExceededIsRejected() {
        val result = BoardGraphValidator.validateJson(
            validMinimalStartGraph(maxWallTimeMs = 10_000L),
            elapsedWallTimeMs = 10_001L,
        )
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "BUDGET_MAX_WALL_TIME_EXCEEDED" })
    }

    @Test
    fun duplicateTopLevelJsonKeyIsRejected() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "dup_key_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": true }
              },
              "seats": {
                "planner": { "role": "planner", "label": "Smuggled", "enabled": false }
              },
              "budget": { "max_nodes": 4, "max_edges": 4, "max_total_iterations": 3, "max_wall_time_ms": 10000 },
              "nodes": [
                { "id": "a", "type": "START", "seat": "planner", "artifact_in": "NONE", "artifact_out": "NONE", "receipt_id": "rcpt_node_a1" }
              ],
              "edges": [],
              "artifacts": [],
              "receipts": [
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "DUPLICATE_JSON_KEY" && it.path.endsWith(".seats") })
    }

    @Test
    fun duplicateNestedJsonKeyIsRejected() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "dup_nested_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": true, "enabled": false }
              },
              "budget": { "max_nodes": 4, "max_edges": 4, "max_total_iterations": 3, "max_wall_time_ms": 10000 },
              "nodes": [
                { "id": "a", "type": "START", "seat": "planner", "artifact_in": "NONE", "artifact_out": "NONE", "receipt_id": "rcpt_node_a1" }
              ],
              "edges": [],
              "artifacts": [],
              "receipts": [
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "DUPLICATE_JSON_KEY" && it.path.endsWith(".enabled") })
    }

    @Test
    fun receiptReusedAcrossNodesIsRejected() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "reuse_rcpt_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": true }
              },
              "budget": { "max_nodes": 4, "max_edges": 4, "max_total_iterations": 3, "max_wall_time_ms": 10000 },
              "nodes": [
                { "id": "a", "type": "START", "seat": "planner", "artifact_in": "NONE", "artifact_out": "NONE", "receipt_id": "rcpt_shared_1" },
                { "id": "b", "type": "WORK_ORDER_GEN", "seat": "planner", "artifact_in": "NONE", "artifact_out": "WORK_ORDER", "receipt_id": "rcpt_shared_1" }
              ],
              "edges": [],
              "artifacts": [
                { "id": "art_wo_1", "type": "WORK_ORDER", "producer_node_id": "b", "receipt_id": "rcpt_shared_1" }
              ],
              "receipts": [
                { "id": "rcpt_shared_1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "DUPLICATE_RECEIPT_USAGE" })
    }

    @Test
    fun missingArtifactForProducingNodeIsRejected() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "missing_art_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": true }
              },
              "budget": { "max_nodes": 4, "max_edges": 4, "max_total_iterations": 3, "max_wall_time_ms": 10000 },
              "nodes": [
                { "id": "wo", "type": "WORK_ORDER_GEN", "seat": "planner", "artifact_in": "NONE", "artifact_out": "WORK_ORDER", "receipt_id": "rcpt_wo_0001" }
              ],
              "edges": [],
              "artifacts": [],
              "receipts": [
                { "id": "rcpt_wo_0001", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "MISSING_ARTIFACT" })
    }

    @Test
    fun duplicateArtifactForSameProducerIsRejected() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "dup_art_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": true }
              },
              "budget": { "max_nodes": 4, "max_edges": 4, "max_total_iterations": 3, "max_wall_time_ms": 10000 },
              "nodes": [
                { "id": "wo", "type": "WORK_ORDER_GEN", "seat": "planner", "artifact_in": "NONE", "artifact_out": "WORK_ORDER", "receipt_id": "rcpt_wo_0001" }
              ],
              "edges": [],
              "artifacts": [
                { "id": "art_wo_1", "type": "WORK_ORDER", "producer_node_id": "wo", "receipt_id": "rcpt_wo_0001" },
                { "id": "art_wo_2", "type": "WORK_ORDER", "producer_node_id": "wo", "receipt_id": "rcpt_wo_0001" }
              ],
              "receipts": [
                { "id": "rcpt_wo_0001", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "DUPLICATE_ARTIFACT_FOR_PRODUCER" })
    }

    @Test
    fun orphanReceiptIsRejected() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "orphan_rcpt_01",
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
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" },
                { "id": "rcpt_orphan_1", "producer_seat": "planner", "sha256": "$shaB", "recorded_at_iso": "$tsB" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "ORPHAN_RECEIPT" })
    }

    @Test
    fun invalidIsoTimestampIsRejected() {
        val result = BoardGraphValidator.validateJson(validMinimalStartGraph(recordedAt = "soon"))
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "INVALID_TIMESTAMP" })
    }

    @Test
    fun seatLabelExceedingMaxLengthIsRejected() {
        val longLabel = "x".repeat(BoardArtifactContract.SEAT_LABEL_MAX_LEN + 1)
        val result = BoardGraphValidator.validateJson(validMinimalStartGraph(seatLabel = longLabel))
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "STRING_TOO_LONG" && it.path == "$.seats.planner.label" })
    }

    @Test
    fun loopTerminationExceedingMaxLengthIsRejected() {
        val longCond = "c".repeat(BoardArtifactContract.LOOP_TERMINATION_MAX_LEN + 1)
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "long_loop_01",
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
                  "loop": { "label": "revise", "max_iterations": 2, "termination_condition": "$longCond" }
                },
                { "id": "e_fwd", "from": "b", "to": "a", "artifact_type": "WORK_ORDER" }
              ],
              "artifacts": [
                { "id": "art_dec_1", "type": "DECISION", "producer_node_id": "a", "receipt_id": "rcpt_node_a1" },
                { "id": "art_wo_1", "type": "WORK_ORDER", "producer_node_id": "b", "receipt_id": "rcpt_node_b1" }
              ],
              "receipts": [
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" },
                { "id": "rcpt_node_b1", "producer_seat": "planner", "sha256": "$shaB", "recorded_at_iso": "$tsB" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "STRING_TOO_LONG" && it.path.endsWith(".termination_condition") })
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
              "artifacts": [
                { "id": "art_dec_1", "type": "DECISION", "producer_node_id": "a", "receipt_id": "rcpt_node_a1" },
                { "id": "art_wo_1", "type": "WORK_ORDER", "producer_node_id": "b", "receipt_id": "rcpt_node_b1" }
              ],
              "receipts": [
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" },
                { "id": "rcpt_node_b1", "producer_seat": "planner", "sha256": "$shaB", "recorded_at_iso": "$tsB" }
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
              "artifacts": [
                { "id": "art_dec_1", "type": "DECISION", "producer_node_id": "a", "receipt_id": "rcpt_node_a1" },
                { "id": "art_wo_1", "type": "WORK_ORDER", "producer_node_id": "b", "receipt_id": "rcpt_node_b1" }
              ],
              "receipts": [
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" },
                { "id": "rcpt_node_b1", "producer_seat": "planner", "sha256": "$shaB", "recorded_at_iso": "$tsB" }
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
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" }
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
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" }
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
              "artifacts": [
                { "id": "art_wo_1", "type": "WORK_ORDER", "producer_node_id": "a", "receipt_id": "rcpt_node_a2" }
              ],
              "receipts": [
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" },
                { "id": "rcpt_node_a2", "producer_seat": "planner", "sha256": "$shaB", "recorded_at_iso": "$tsB" }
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
              "artifacts": [
                { "id": "art_web_1", "type": "WEBPAGE", "producer_node_id": "w", "receipt_id": "rcpt_node_w1" }
              ],
              "receipts": [
                { "id": "rcpt_node_s1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" },
                { "id": "rcpt_node_w1", "producer_seat": "planner", "sha256": "$shaB", "recorded_at_iso": "$tsB" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "ILLEGAL_STATE_TRANSITION" })
    }

    @Test
    fun disabledSeatIsRejected() {
        val result = BoardGraphValidator.validateJson(validMinimalStartGraph(seatEnabled = false))
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "DISABLED_SEAT" })
    }

    @Test
    fun unknownSeatIsRejected() {
        val result = BoardGraphValidator.validateJson(validMinimalStartGraph(nodeSeat = "ghost_seat"))
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "UNKNOWN_SEAT" })
    }

    @Test
    fun missingReceiptIsRejected() {
        val result = BoardGraphValidator.validateJson(validMinimalStartGraph(nodeReceiptId = "rcpt_missing_1"))
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "MISSING_RECEIPT" })
    }

    @Test
    fun receiptSeatMismatchIsRejected() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "rcpt_mismatch_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": true },
                "builder": { "role": "builder", "label": "Builder", "enabled": true }
              },
              "budget": { "max_nodes": 4, "max_edges": 4, "max_total_iterations": 3, "max_wall_time_ms": 10000 },
              "nodes": [
                { "id": "a", "type": "START", "seat": "planner", "artifact_in": "NONE", "artifact_out": "NONE", "receipt_id": "rcpt_node_a1" }
              ],
              "edges": [],
              "artifacts": [],
              "receipts": [
                { "id": "rcpt_node_a1", "producer_seat": "builder", "sha256": "$shaA", "recorded_at_iso": "$tsA" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "RECEIPT_SEAT_MISMATCH" })
    }

    @Test
    fun budgetMaxNodesOverflowIsRejected() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "budget_nodes_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": true }
              },
              "budget": { "max_nodes": 1, "max_edges": 4, "max_total_iterations": 3, "max_wall_time_ms": 10000 },
              "nodes": [
                { "id": "a", "type": "START", "seat": "planner", "artifact_in": "NONE", "artifact_out": "NONE", "receipt_id": "rcpt_node_a1" },
                { "id": "b", "type": "WORK_ORDER_GEN", "seat": "planner", "artifact_in": "NONE", "artifact_out": "WORK_ORDER", "receipt_id": "rcpt_node_b1" }
              ],
              "edges": [],
              "artifacts": [
                { "id": "art_wo_1", "type": "WORK_ORDER", "producer_node_id": "b", "receipt_id": "rcpt_node_b1" }
              ],
              "receipts": [
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" },
                { "id": "rcpt_node_b1", "producer_seat": "planner", "sha256": "$shaB", "recorded_at_iso": "$tsB" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "BUDGET_MAX_NODES_EXCEEDED" })
    }

    @Test
    fun budgetMaxEdgesOverflowIsRejected() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "budget_edges_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": true }
              },
              "budget": { "max_nodes": 4, "max_edges": 0, "max_total_iterations": 3, "max_wall_time_ms": 10000 },
              "nodes": [
                { "id": "a", "type": "START", "seat": "planner", "artifact_in": "NONE", "artifact_out": "NONE", "receipt_id": "rcpt_node_a1" },
                { "id": "b", "type": "WORK_ORDER_GEN", "seat": "planner", "artifact_in": "NONE", "artifact_out": "WORK_ORDER", "receipt_id": "rcpt_node_b1" }
              ],
              "edges": [
                { "id": "e1", "from": "a", "to": "b", "artifact_type": "NONE" }
              ],
              "artifacts": [
                { "id": "art_wo_1", "type": "WORK_ORDER", "producer_node_id": "b", "receipt_id": "rcpt_node_b1" }
              ],
              "receipts": [
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" },
                { "id": "rcpt_node_b1", "producer_seat": "planner", "sha256": "$shaB", "recorded_at_iso": "$tsB" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "BUDGET_MAX_EDGES_EXCEEDED" })
    }

    @Test
    fun budgetMaxIterationsOverflowIsRejected() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "budget_iter_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": true }
              },
              "budget": { "max_nodes": 4, "max_edges": 4, "max_total_iterations": 1, "max_wall_time_ms": 10000 },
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
                  "loop": { "label": "revise", "max_iterations": 2, "termination_condition": "approved" }
                },
                { "id": "e_fwd", "from": "b", "to": "a", "artifact_type": "WORK_ORDER" }
              ],
              "artifacts": [
                { "id": "art_dec_1", "type": "DECISION", "producer_node_id": "a", "receipt_id": "rcpt_node_a1" },
                { "id": "art_wo_1", "type": "WORK_ORDER", "producer_node_id": "b", "receipt_id": "rcpt_node_b1" }
              ],
              "receipts": [
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" },
                { "id": "rcpt_node_b1", "producer_seat": "planner", "sha256": "$shaB", "recorded_at_iso": "$tsB" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload)
        assertFalse(result.isValid)
        assertTrue(result.issues.any { it.code == "BUDGET_MAX_ITERATIONS_EXCEEDED" })
    }

    @Test
    fun fullJourneyRequiresStartTerminalAndConnectivity() {
        val payload = """
            {
              "schema_version": "0.1.0",
              "graph_id": "journey_01",
              "seats": {
                "planner": { "role": "planner", "label": "Planner", "enabled": true }
              },
              "budget": { "max_nodes": 4, "max_edges": 4, "max_total_iterations": 3, "max_wall_time_ms": 10000 },
              "nodes": [
                { "id": "a", "type": "START", "seat": "planner", "artifact_in": "NONE", "artifact_out": "NONE", "receipt_id": "rcpt_node_a1" },
                { "id": "b", "type": "WORK_ORDER_GEN", "seat": "planner", "artifact_in": "NONE", "artifact_out": "WORK_ORDER", "receipt_id": "rcpt_node_b1" }
              ],
              "edges": [],
              "artifacts": [
                { "id": "art_wo_1", "type": "WORK_ORDER", "producer_node_id": "b", "receipt_id": "rcpt_node_b1" }
              ],
              "receipts": [
                { "id": "rcpt_node_a1", "producer_seat": "planner", "sha256": "$shaA", "recorded_at_iso": "$tsA" },
                { "id": "rcpt_node_b1", "producer_seat": "planner", "sha256": "$shaB", "recorded_at_iso": "$tsB" }
              ]
            }
        """.trimIndent()

        val result = BoardGraphValidator.validateJson(payload, requireFullJourney = true)
        assertFalse(result.isValid)
        val codes = result.issues.map { it.code }.toSet()
        assertTrue("MISSING_TERMINAL_NODE" in codes)
        assertTrue("UNREACHABLE_NODE" in codes)
    }
}
