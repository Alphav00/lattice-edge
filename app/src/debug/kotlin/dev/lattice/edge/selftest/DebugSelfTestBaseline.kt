package dev.lattice.edge.selftest

import dev.lattice.edge.BuildConfig
import dev.lattice.edge.runner.GraphLoader
import dev.lattice.edge.runner.GraphValidator
import dev.lattice.edge.runner.HostProfile

/**
 * Baseline non-destructive checks seeded into the debug Self-Tester foundation.
 * Future PRs add feature/fix-specific checks here or register them into the shared registry.
 */
object DebugSelfTestBaseline {
    private val VALID_SMOKE_GRAPH_JSON = """
        {
          "format": "lattice-runner/graph@1",
          "id": "selftest-smoke-graph",
          "version": 1,
          "title": "Self-Test Smoke Graph",
          "owner_goal": "Verify GraphLoader and GraphValidator accept a minimal bounded graph.",
          "limits": {
            "max_retries": 0,
            "max_depth": 2,
            "max_fan_out": 1,
            "max_tokens": 256,
            "max_cost_usd": 0.0,
            "total_wall_seconds": 10,
            "max_node_runs": 2
          },
          "nodes": [
            { "id": "in", "kind": "input", "name": "Input" },
            { "id": "out", "kind": "sink", "name": "Sink" }
          ],
          "edges": [
            { "from": "in", "to": "out", "type": "flow" }
          ]
        }
    """.trimIndent()

    private val INVALID_NO_LIMITS_GRAPH_JSON = """
        {
          "format": "lattice-runner/graph@1",
          "id": "selftest-missing-limits",
          "version": 1,
          "title": "Invalid Missing Limits",
          "owner_goal": "Confirm unbounded graphs are rejected.",
          "nodes": [],
          "edges": []
        }
    """.trimIndent()

    /**
     * Builds the default registry populated with baseline checks.
     * Pass [snapshotProvider] from an Activity/Compose host to exercise real snapshot capture.
     */
    fun createRegistry(
        snapshotProvider: (suspend () -> DebugSelfTestSnapshot?)? = null,
    ): DebugSelfTestRegistry = DebugSelfTestRegistry()
        .register(buildMetadataCheck())
        .register(runnerGraphValidatorCheck())
        .register(snapshotHookSmokeCheck(snapshotProvider))

    fun buildMetadataCheck(): DebugSelfTestCase = DebugSelfTestCase(
        id = "core.build.metadata",
        prRef = "foundation",
        area = "build",
        title = "Debug BuildConfig metadata present",
        run = {
            val ok = BuildConfig.DEBUG &&
                BuildConfig.APPLICATION_ID.isNotBlank() &&
                BuildConfig.VERSION_NAME.isNotBlank() &&
                BuildConfig.VERSION_CODE > 0
            val evidence = "debug=${BuildConfig.DEBUG}, appId=${BuildConfig.APPLICATION_ID}, " +
                "version=${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), label=${BuildConfig.BUILD_LABEL}"
            DebugSelfTestOutcome(
                status = if (ok) DebugSelfTestStatus.PASS else DebugSelfTestStatus.FAIL,
                evidence = evidence,
            )
        },
    )

    fun runnerGraphValidatorCheck(): DebugSelfTestCase = DebugSelfTestCase(
        id = "runner.graph.validator",
        prRef = "foundation",
        area = "runner",
        title = "Runner graph loader & validator contract",
        run = {
            val validLoad = GraphLoader.load(VALID_SMOKE_GRAPH_JSON)
            val validGraph = validLoad.graph
                ?: return@DebugSelfTestCase DebugSelfTestOutcome(
                    DebugSelfTestStatus.FAIL,
                    "Valid smoke graph failed to load: ${validLoad.problems.joinToString { it.code.name }}",
                )
            val validProblems = GraphValidator.validate(validGraph, HostProfile.PIXEL)
            if (validProblems.isNotEmpty()) {
                return@DebugSelfTestCase DebugSelfTestOutcome(
                    DebugSelfTestStatus.FAIL,
                    "Valid smoke graph reported problems: ${validProblems.joinToString { "${it.code.name}: ${it.message}" }}",
                )
            }
            val invalidLoad = GraphLoader.load(INVALID_NO_LIMITS_GRAPH_JSON)
            if (invalidLoad.graph != null || invalidLoad.problems.isEmpty()) {
                return@DebugSelfTestCase DebugSelfTestOutcome(
                    DebugSelfTestStatus.FAIL,
                    "Expected missing-limits graph to be rejected, but load succeeded or reported no problems.",
                )
            }
            DebugSelfTestOutcome(
                status = DebugSelfTestStatus.PASS,
                evidence = "valid_nodes=${validGraph.nodes.size}, host=pixel, valid_problems=0, " +
                    "invalid_rejected=${invalidLoad.problems.first().code.name}, sha256_12=${validGraph.canonicalSha256.take(12)}",
            )
        },
    )

    fun snapshotHookSmokeCheck(
        snapshotProvider: (suspend () -> DebugSelfTestSnapshot?)? = null,
    ): DebugSelfTestCase = DebugSelfTestCase(
        id = "debug.snapshot.hook",
        prRef = "foundation",
        area = "snapshot",
        title = "Snapshot capture hook smoke check",
        run = {
            if (snapshotProvider == null) {
                DebugSelfTestOutcome(
                    status = DebugSelfTestStatus.SKIP,
                    evidence = "No active window/view snapshot provider attached (headless mode).",
                )
            } else {
                DebugSelfTestOutcome(
                    status = DebugSelfTestStatus.PASS,
                    evidence = "Snapshot provider attached; hook invoked post-run.",
                )
            }
        },
        captureSnapshot = snapshotProvider,
    )
}
