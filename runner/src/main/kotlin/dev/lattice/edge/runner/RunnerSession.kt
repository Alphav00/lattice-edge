package dev.lattice.edge.runner

import java.io.File
import java.net.URI
import java.net.InetAddress
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * The prototype's terminal front end (`run` and `log`). It drives [GraphRunner] start to finish:
 * a hold step prints what to copy out and takes the pasted answer, a gate or human step asks Chi,
 * and every transition lands in the sealed file log first, so quitting at any prompt and running
 * the same command again resumes where it stopped. Nothing is sent anywhere unless Chi turns a
 * seat on with `--seat`.
 */
class RunnerSession(
    private val graph: RunnerGraph,
    private val store: CheckpointStore,
    private val seats: Map<String, Seat>,
    private val out: (String) -> Unit,
    private val readLine: () -> String?,
) {
    private val runner = GraphRunner(graph, seats, store)

    /** Returns the CLI exit code: 0 finished, 3 paused (resume later), 1 stopped or refused. */
    fun run(threadId: String, input: String?): Int {
        var outcome = if (store.read(threadId).isEmpty()) {
            val first = input ?: ask("Input for ${graph.nodes.first { it.kind == NodeKind.INPUT }.id}") ?: return quit(threadId)
            out("Starting ${graph.id} as thread \"$threadId\".")
            runner.start(threadId, first)
        } else {
            out("Resuming thread \"$threadId\" from its log (${store.read(threadId).size} records).")
            runner.resume(threadId)
        }
        while (true) {
            when (val o = outcome) {
                is RunOutcome.Finished -> {
                    val records = store.read(threadId)
                    val sealed = LogVerifier.verify(records) == null
                    out("Finished at ${o.sinks.joinToString()}. ${records.size} records, log ${if (sealed) "verified" else "FAILED its check"}.")
                    o.sinks.forEach { sink -> records.lastOrNull { it.nodeId == sink }?.output?.let { out("  $sink got: ${it.trim()}") } }
                    return 0
                }
                is RunOutcome.Stopped -> { out("Stopped: ${o.reason}"); return 1 }
                is RunOutcome.Refused -> {
                    out("The advocate refused this graph before anything ran:")
                    o.report.graphFindings.forEach { out("  $it") }
                    o.report.steps.filter { it.verdict == Verdict.REFUSE }.forEach { s -> s.reasons.forEach { out("  ${s.nodeId}: $it") } }
                    return 1
                }
                is RunOutcome.Parked -> {
                    val answer = answerFor(threadId, o) ?: return quit(threadId)
                    outcome = runner.resume(threadId, answer)
                }
            }
        }
    }

    private fun answerFor(threadId: String, parked: RunOutcome.Parked): Answer? {
        val id = parked.nodeId
        val node = graph.nodeById.getValue(id)
        val last = store.read(threadId).last { it.nodeId == id }
        out("")
        out("== ${node.name ?: id} ($id, ${node.kind.name.lowercase()}) ==")
        out(parked.reason + if (last.note.isNotBlank()) " [${last.note}]" else "")
        return when {
            last.state == NodeState.HELD -> {
                out("Copy this out and run it by hand:")
                out("----")
                out(last.output ?: "")
                out("----")
                branchAfter(id)?.let { out("The next step is the branch \"${it.id}\": answer with one of: ${conditions(it).joinToString(", ")}") }
                val pasted = askBlock("Paste the answer, then a line with only a dot. Type q to stop here, r to reject.") ?: return null
                if (pasted == "r") Answer(id, approve = false) else Answer(id, output = pasted)
            }
            node.kind == NodeKind.BRANCH -> {
                val pick = ask("Pick a path (${conditions(node).joinToString(", ")}), r to reject, q to stop") ?: return null
                if (pick == "r") Answer(id, approve = false) else Answer(id, output = pick)
            }
            else -> {
                node.params["ask"]?.let { out(it) }
                parked.payload?.let { p ->
                    out("Next: ${p.proposedAction}")
                    out("Budget it may use: up to ${p.maxTokens} tokens, USD ${"%.2f".format(p.maxCostUsd)}")
                    if (p.sideEffects.isNotEmpty()) out("Side effects: ${p.sideEffects.joinToString()}")
                    if (p.fatTail) out("This is a fat-tail path: it always waits for you.")
                    if (p.escalated) out("You escalated this step earlier.")
                }
                val input = inputShown(threadId, id)
                if (input.isNotBlank()) out("It passes on: ${input.trim().take(400)}")
                when (ask("a approve, e edit what it passes on, r reject, x escalate (stay parked), q stop")) {
                    null -> null
                    "a" -> Answer(id)
                    "r" -> Answer(id, approve = false)
                    "x" -> Answer(id, escalate = true)
                    "e" -> askBlock("Type the new value, then a line with only a dot.")?.let { Answer(id, output = it) }
                    else -> { out("Answer a, e, r, x or q."); answerFor(threadId, parked) }
                }
            }
        }
    }

    private fun branchAfter(id: String) =
        graph.forwardEdges.filter { it.from == id }.map { graph.nodeById.getValue(it.to) }.firstOrNull { it.kind == NodeKind.BRANCH }

    private fun conditions(branch: RunnerNode) = graph.edges.filter { it.from == branch.id }.mapNotNull { it.condition }.distinct()

    private fun inputShown(threadId: String, id: String): String {
        val records = store.read(threadId)
        return graph.forwardEdges.filter { it.to == id }
            .mapNotNull { e -> records.lastOrNull { it.nodeId == e.from && it.state == NodeState.DONE }?.output }
            .joinToString("\n")
    }

    private fun ask(prompt: String): String? {
        out("$prompt > ")
        val line = readLine()?.trim() ?: return null
        return if (line == "q") null else line
    }

    private fun askBlock(prompt: String): String? {
        out(prompt)
        val lines = mutableListOf<String>()
        while (true) {
            val line = readLine() ?: return null
            if (lines.isEmpty() && line.trim() == "q") return null
            if (lines.isEmpty() && line.trim() == "r") return "r"
            if (line.trim() == ".") return lines.joinToString("\n")
            lines += line
        }
    }

    private fun quit(threadId: String): Int {
        out("Paused. Everything so far is in the log; run the same command again to carry on from here.")
        out("Thread: $threadId")
        return 3
    }

    companion object {
        /** Seats the prototype can run for real, each only when Chi names it with `--seat`. */
        val BUILT_IN: Map<String, Seat> = mapOf(
            "fetch_url" to Seat { _, input ->
                val url = input.trim().lines().first().trim()
                val uri = publicWebAddress(url)
                // Redirects are not followed: a public page could otherwise bounce the request to a private address.
                val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build()
                val response = client.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20)).GET().build(), HttpResponse.BodyHandlers.ofInputStream())
                require(response.statusCode() !in 300..399) { "fetch_url got a redirect (HTTP ${response.statusCode()}); it does not follow redirects. Use the final address." }
                val bytes = response.body().use { it.readNBytes(MAX_FETCH_BYTES + 1) }
                require(response.statusCode() in 200..299) { "fetch_url got HTTP ${response.statusCode()}." }
                require(bytes.size <= MAX_FETCH_BYTES) { "fetch_url stopped: the page is over ${MAX_FETCH_BYTES / 1024} KB." }
                val text = String(bytes, Charsets.UTF_8).replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
                    .replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
                SeatResult(text.take(6000))
            },
        )

        /**
         * Refuses any address that is not a public web address: not http(s), no host, or a host that
         * resolves to loopback, private, link-local, carrier-grade NAT, unique-local or multicast space.
         * Known gap: DNS can change between this check and the connect (rebinding); see the packet.
         */
        fun publicWebAddress(url: String): URI {
            val uri = runCatching { URI(url) }.getOrNull()
            require(uri != null && (uri.scheme == "https" || uri.scheme == "http") && !uri.host.isNullOrEmpty()) { "fetch_url needs a web address, got \"$url\"." }
            require(uri.userInfo == null) { "fetch_url does not send user names or passwords in addresses." }
            val addresses = runCatching { InetAddress.getAllByName(uri.host).toList() }.getOrElse { throw IllegalArgumentException("fetch_url cannot find ${uri.host}.") }
            addresses.forEach { a -> require(isPublic(a)) { "fetch_url will not reach ${uri.host} (${a.hostAddress}): it is a private or local address." } }
            return uri
        }

        fun isPublic(a: InetAddress): Boolean {
            if (a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return false
            val b = a.address
            if (b.size == 4) {
                val x = b[0].toInt() and 0xff; val y = b[1].toInt() and 0xff
                val z = b[2].toInt() and 0xff
                if (x == 0 || x == 10 || x == 127 || (x == 100 && y in 64..127) || (x == 169 && y == 254) ||
                    (x == 172 && y in 16..31) || (x == 192 && y == 168) || x >= 224 ||
                    (x == 192 && y == 0 && z == 0) || (x == 192 && y == 0 && z == 2) || (x == 198 && y in 18..19) ||
                    (x == 198 && y == 51 && z == 100) || (x == 203 && y == 0 && z == 113)) return false
            } else {
                val x = b[0].toInt() and 0xff
                if ((x and 0xfe) == 0xfc) return false // fc00::/7 unique local
                val y = b[1].toInt() and 0xff
                if (x == 0x20 && y == 0x01 && b[2].toInt() == 0 && b[3].toInt() == 0) return false // 2001::/32 Teredo
                if (x == 0x20 && y == 0x01 && (b[2].toInt() and 0xff) == 0x0d && (b[3].toInt() and 0xff) == 0xb8) return false // 2001:db8::/32 documentation
                if (x == 0x00 && y == 0x64 && (b[2].toInt() and 0xff) == 0xff && (b[3].toInt() and 0xff) == 0x9b) return false // 64:ff9b::/96 NAT64
                // IPv4-mapped (::ffff:a.b.c.d): judge the IPv4 address.
                if (b.take(10).all { it.toInt() == 0 } && (b[10].toInt() and 0xff) == 0xff && (b[11].toInt() and 0xff) == 0xff) {
                    return isPublic(InetAddress.getByAddress(b.copyOfRange(12, 16)))
                }
            }
            return true
        }

        /** Prints a thread's log, oldest first, and says whether its hash chain holds. */
        fun printLog(store: CheckpointStore, threadId: String, out: (String) -> Unit): Int {
            val records = try { store.read(threadId) } catch (e: CorruptLogException) { out("Hash chain FAILED: ${e.message}"); return 1 }
            if (records.isEmpty()) { out("No log for thread \"$threadId\"."); return 2 }
            records.forEach { r ->
                val output = r.output?.trim()?.replace("\n", " ")?.take(60)?.let { " -> $it" } ?: ""
                out("#%02d %-16s %-17s %s %s%s".format(r.seq, r.nodeId, r.state, r.hash.take(8), r.note.take(70), output))
            }
            val problem = LogVerifier.verify(records)
            out(if (problem == null) "Hash chain verified: ${records.size} records." else "Hash chain FAILED: $problem")
            return if (problem == null) 0 else 1
        }

        const val MAX_FETCH_BYTES = 2 * 1024 * 1024

        fun fileStore(dir: String) = FileCheckpointStore(File(dir))
    }
}
