package dev.lattice.edge.runner

import java.io.File
import kotlin.system.exitProcess

private const val USAGE = """Lattice Runner
  check <graph.json> [--host pixel|pc|golden]      load and check a graph; exit 0 when clean
  simulate <graph.json> [--host pixel|pc|golden]   check, then dry-run every step against Chi's rules;
                                                   exit 0 all allowed, 3 something waits for Chi, 1 refused"""

/** Command-line entry. Nothing here runs a node: check validates, simulate is a dry run. */
fun main(args: Array<String>) {
    exitProcess(runCli(args.toList(), ::println))
}

/** Testable body of [main]. Exit: 0 clean, 1 problems or refusal, 2 bad usage, 3 needs Chi. */
fun runCli(args: List<String>, out: (String) -> Unit): Int {
    val command = args.firstOrNull()
    if (args.size !in listOf(2, 4) || command !in listOf("check", "simulate")) {
        out(USAGE)
        return 2
    }
    val host = if (args.size == 4) {
        if (args[2] != "--host") {
            out(USAGE)
            return 2
        }
        HostProfile.named(args[3]) ?: run {
            out("Unknown host \"${args[3]}\". Known: pixel, pc, golden.")
            return 2
        }
    } else {
        null
    }
    val file = File(args[1])
    if (!file.isFile) {
        out("No file at ${file.path}.")
        return 2
    }
    val loaded = GraphLoader.load(file.readText())
    val problems = loaded.graph?.let { GraphValidator.validate(it, host) } ?: loaded.problems
    if (problems.isNotEmpty()) {
        out("${problems.size} problem(s) in ${file.name}:")
        problems.forEach { out("  [${it.code}] ${it.message}") }
        return 1
    }
    val g = loaded.graph!!
    out("OK ${g.id} v${g.version}: ${g.nodes.size} nodes, ${g.edges.size} edges${host?.let { " on ${it.name}" } ?: ""}.")
    if (command == "check") return 0

    val report = Advocate.simulate(g)
    report.steps.forEachIndexed { i, step ->
        out("  ${i + 1}. ${step.nodeId}: ${step.state} ${step.verdict}${step.reasons.joinToString("") { "\n       $it" }}")
    }
    report.graphFindings.forEach { out("  graph: $it") }
    out("Dry run verdict: ${report.verdict}. Nothing was run.")
    return when (report.verdict) {
        Verdict.ALLOW -> 0
        Verdict.ASK -> 3
        Verdict.REFUSE -> 1
    }
}
