package dev.lattice.edge.runner

import java.io.File
import kotlin.system.exitProcess

private const val USAGE = """Lattice Runner
  check <graph.json> [--host pixel|pc|golden]   load and check a graph; exit 0 when it is clean"""

/** Command-line entry. R1 only checks graphs; running them comes in R2. */
fun main(args: Array<String>) {
    exitProcess(runCli(args.toList(), ::println))
}

/** Testable body of [main]. Returns the process exit code: 0 clean, 1 problems, 2 bad usage. */
fun runCli(args: List<String>, out: (String) -> Unit): Int {
    if (args.size !in listOf(2, 4) || args[0] != "check") {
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
    if (problems.isEmpty()) {
        val g = loaded.graph!!
        out("OK ${g.id} v${g.version}: ${g.nodes.size} nodes, ${g.edges.size} edges${host?.let { " on ${it.name}" } ?: ""}.")
        return 0
    }
    out("${problems.size} problem(s) in ${file.name}:")
    problems.forEach { out("  [${it.code}] ${it.message}") }
    return 1
}
