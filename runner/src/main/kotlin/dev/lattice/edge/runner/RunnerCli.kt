package dev.lattice.edge.runner

import java.io.File
import kotlin.system.exitProcess

private const val USAGE = """Lattice Runner
  check <graph.json> [--host pixel|pc|golden]      load and check a graph; exit 0 when clean
  simulate <graph.json> [--host pixel|pc|golden]   check, then dry-run every step against Chi's rules;
                                                   exit 0 all allowed, 3 something waits for Chi, 1 refused
  run <graph.json> [--thread NAME] [--input TEXT] [--dir DIR] [--seat fetch_url] [--host pixel|pc|golden]
                                                   run it for real, step by step: hold steps show what to copy
                                                   out, gates ask you; q at any prompt pauses, run again resumes
  log <thread> [--dir DIR]                         print a run's log and check its hash chain"""

/** Command-line entry. check validates, simulate is a dry run, run drives a graph, log reads one. */
fun main(args: Array<String>) {
    exitProcess(runCli(args.toList(), ::println, ::readLine))
}

private const val DEFAULT_DIR = "runner-logs"

/** Testable body of [main]. Exit: 0 clean, 1 problems or refusal, 2 bad usage, 3 needs Chi. */
fun runCli(args: List<String>, out: (String) -> Unit, readLine: () -> String? = { null }): Int {
    val command = args.firstOrNull()
    if (command == "run" || command == "log") return runOrLog(args, out, readLine)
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

/** `run` and `log`: flags may come in any order after the first argument. */
private fun runOrLog(args: List<String>, out: (String) -> Unit, readLine: () -> String?): Int {
    if (args.size < 2) { out(USAGE); return 2 }
    val flags = mutableMapOf<String, String>()
    val seatNames = mutableListOf<String>()
    var i = 2
    while (i < args.size) {
        val key = args[i]
        val value = args.getOrNull(i + 1)
        if (key !in listOf("--thread", "--input", "--dir", "--seat", "--host") || value == null) { out(USAGE); return 2 }
        if (key == "--seat") seatNames += value else flags[key] = value
        i += 2
    }
    val store = RunnerSession.fileStore(flags["--dir"] ?: DEFAULT_DIR)
    if (args[0] == "log") return RunnerSession.printLog(store, args[1], out)

    val file = File(args[1])
    if (!file.isFile) { out("No file at ${file.path}."); return 2 }
    val host = flags["--host"]?.let { HostProfile.named(it) ?: run { out("Unknown host \"$it\". Known: pixel, pc, golden."); return 2 } }
    val unknown = seatNames.filter { it !in RunnerSession.BUILT_IN }
    if (unknown.isNotEmpty()) { out("No built-in seat named ${unknown.joinToString()}. Built in: ${RunnerSession.BUILT_IN.keys.joinToString()}."); return 2 }
    val loaded = GraphLoader.load(file.readText())
    val problems = loaded.graph?.let { GraphValidator.validate(it, host) } ?: loaded.problems
    if (problems.isNotEmpty()) {
        out("${problems.size} problem(s) in ${file.name}; nothing was run:")
        problems.forEach { out("  [${it.code}] ${it.message}") }
        return 1
    }
    val graph = loaded.graph!!
    val seats = seatNames.associateWith { RunnerSession.BUILT_IN.getValue(it) }
    if (seats.isEmpty()) out("No seats are on, so every model and tool step is copy-out: nothing leaves this machine.")
    else out("Seats on: ${seats.keys.joinToString()}. Every other step is copy-out.")
    return RunnerSession(graph, store, seats, out, readLine).run(flags["--thread"] ?: graph.id, flags["--input"])
}
