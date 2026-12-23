package dev.lattice.edge.selftest

import dev.lattice.edge.BuildConfig
import dev.lattice.edge.runner.GraphLoader
import dev.lattice.edge.runner.GraphValidator
import dev.lattice.edge.runner.HostProfile
import dev.lattice.edge.tools.LocalTools
import dev.lattice.edge.tools.ToolArgs
import dev.lattice.edge.tools.ToolBinding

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
        .register(decideContractCheck())
        .register(runnerReadOnlyToolsBindingCheck())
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

    fun decideContractCheck(): DebugSelfTestCase = DebugSelfTestCase(
        id = "decide.contract.and_route",
        prRef = "PR-B",
        area = "decide",
        title = "Decide tool contract, mutual exclusion & Nano binding guard",
        run = {
            val spec = LocalTools.spec(LocalTools.DECIDE)
                ?: return@DebugSelfTestCase DebugSelfTestOutcome(
                    DebugSelfTestStatus.FAIL,
                    "LocalTools.DECIDE spec missing.",
                )
            val exampleJson = spec.example?.removePrefix("${LocalTools.DECIDE} ")
                ?: return@DebugSelfTestCase DebugSelfTestOutcome(
                    DebugSelfTestStatus.FAIL,
                    "LocalTools.DECIDE example missing.",
                )
            val validErr = ToolArgs.validate(spec, exampleJson)
            if (validErr != null) {
                return@DebugSelfTestCase DebugSelfTestOutcome(
                    DebugSelfTestStatus.FAIL,
                    "Decide example failed ToolArgs.validate: $validErr",
                )
            }
            val bothErr = ToolArgs.validate(
                spec,
                """{"situation":"rain","options":"a: stay dry","question":"Is it raining?"}""",
            )
            if (bothErr == null) {
                return@DebugSelfTestCase DebugSelfTestOutcome(
                    DebugSelfTestStatus.FAIL,
                    "Expected decide with both options and question to be rejected.",
                )
            }
            val neitherErr = ToolArgs.validate(spec, """{"situation":"rain"}""")
            if (neitherErr == null) {
                return@DebugSelfTestCase DebugSelfTestOutcome(
                    DebugSelfTestStatus.FAIL,
                    "Expected decide with neither options nor question to be rejected.",
                )
            }
            val nanoEmpty = ToolBinding.NANO_BINDABLE.isEmpty()
            val mentions740m = spec.description.contains("740M")
            val ok = nanoEmpty && mentions740m
            DebugSelfTestOutcome(
                status = if (ok) DebugSelfTestStatus.PASS else DebugSelfTestStatus.FAIL,
                evidence = "example_valid=true, both_rejected=true, neither_rejected=true, " +
                    "nano_bindable_empty=$nanoEmpty, desc_mentions_740M=$mentions740m",
            )
        },
    )

    fun runnerReadOnlyToolsBindingCheck(): DebugSelfTestCase = DebugSelfTestCase(
        id = "tools.runner.readonly_binding",
        prRef = "PR-C",
        area = "tools",
        title = "Read-only Runner/Board/Graph tools bound & non-side-effect",
        run = {
            val expected = listOf(
                LocalTools.RUNNER_STATUS,
                LocalTools.BOARD_SUMMARY,
                LocalTools.GRAPH_INSPECT,
            )
            val missing = expected.filter { it !in ToolBinding.GEMMA_BINDABLE }
            if (missing.isNotEmpty()) {
                return@DebugSelfTestCase DebugSelfTestOutcome(
                    DebugSelfTestStatus.FAIL,
                    "Missing from GEMMA_BINDABLE: $missing",
                )
            }
            val sideEffects = expected.filter { LocalTools.spec(it)?.sideEffect == true }
            if (sideEffects.isNotEmpty()) {
                return@DebugSelfTestCase DebugSelfTestOutcome(
                    DebugSelfTestStatus.FAIL,
                    "Expected read-only tools to have sideEffect=false, found true for: $sideEffects",
                )
            }
            val badExamples = expected.mapNotNull { name ->
                val s = LocalTools.spec(name) ?: return@mapNotNull "$name:missing_spec"
                val json = s.example?.removePrefix("$name ") ?: return@mapNotNull "$name:missing_example"
                ToolArgs.validate(s, json)?.let { "$name:$it" }
            }
            if (badExamples.isNotEmpty()) {
                return@DebugSelfTestCase DebugSelfTestOutcome(
                    DebugSelfTestStatus.FAIL,
                    "Invalid examples: $badExamples",
                )
            }
            val nanoLeak = expected.filter { it in ToolBinding.NANO_BINDABLE }
            DebugSelfTestOutcome(
                status = if (nanoLeak.isEmpty()) DebugSelfTestStatus.PASS else DebugSelfTestStatus.FAIL,
                evidence = "gemma_bound=${expected.size}/3, side_effects=0, bad_examples=0, nano_leak=${nanoLeak.size}",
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
