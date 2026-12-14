package dev.lattice.edge.graph

/**
 * The Phi graph contract.
 *
 * A node has seven fields only: `id`, `name`, `module`, `layer`, `heartbeats`, `expr_bytes` and
 * `deps`. `deps` lists the downstream dependents, so an edge goes from the node to the id in its
 * `deps`. A wave that feeds a seed is a leak: it is a backward edge and it is reported, never
 * repaired.
 *
 * Every derived value (rank, fan-in, fan-out, proof density, tier, boundary leak) is computed here
 * and is never read from the input.
 */
data class PhiNodeInput(
    val id: String,
    val name: String,
    val module: String,
    val layer: String,
    val heartbeats: Long,
    val exprBytes: Long,
    val deps: List<String>,
)

/** The two layers of a Phi graph. A wave-to-seed edge is the only leak. */
enum class PhiLayer(val wire: String) {
    ALGEBRAIC_SEED("algebraic_seed"),
    ANALYTIC_WAVE("analytic_wave"),
    ;

    companion object {
        fun of(wire: String): PhiLayer? = entries.firstOrNull { it.wire == wire }
    }
}

/** The four proof-density tiers. Boundaries belong to the upper tier. */
enum class PhiTier {
    T0_DORMANT,
    T1_SPARSE,
    T2_NOMINAL,
    T3_DENSE,
    ;

    companion object {
        fun of(proofDensity: Double): PhiTier = when {
            proofDensity < 0.01 -> T0_DORMANT
            proofDensity < 0.10 -> T1_SPARSE
            proofDensity < 1.00 -> T2_NOMINAL
            else -> T3_DENSE
        }
    }
}

/** A validated node. [deps] holds downstream node ids; [exprBytes] may be zero. */
data class PhiNode(
    val id: String,
    val name: String,
    val module: String,
    val layer: PhiLayer,
    val heartbeats: Long,
    val exprBytes: Long,
    val deps: List<String>,
) {
    /** Number of downstream dependents. */
    val fanOut: Int get() = deps.size

    /** Heartbeats per expression byte. The divisor is at least 1, so the value is never infinite. */
    val proofDensity: Double get() = heartbeats.toDouble() / maxOf(exprBytes, 1L)

    val tier: PhiTier get() = PhiTier.of(proofDensity)
}

/** One edge, from upstream [from] to downstream [to]. [leak] is true only for wave to seed. */
data class PhiEdge(val from: String, val to: String, val leak: Boolean)

/** One error. The code set is fixed; a caller may rely on the codes and not on the message text. */
data class PhiError(val code: String, val path: String, val message: String) {
    companion object {
        const val SCHEMA = "E_SCHEMA_INVALID"
        const val DUPLICATE_ID = "E_DUPLICATE_ID"
        const val UNKNOWN_DEP = "E_UNKNOWN_DEP"
        const val SELF_DEP = "E_SELF_DEP"
        const val CYCLE = "E_CYCLE_DETECTED"
    }
}

/** The result of reading an input list. A failed parse holds every error it found. */
sealed interface PhiParse {
    data class Ok(val graph: PhiGraph) : PhiParse
    data class Failed(val errors: List<PhiError>) : PhiParse
}

/**
 * Reads and validates the seven-field input.
 *
 * A field that breaks its rule gives [PhiError.SCHEMA]. Duplicate ids, unknown deps, self deps and
 * cycles give their own codes. The graph is built only when the input has no error.
 */
@ExperimentalPhiApi
object PhiParser {
    const val MAX_DEPS = 512
    const val MAX_COUNT = 1_000_000_000L
    const val MAX_NAME = 128

    private val ID = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")
    private val MODULE = Regex("^[a-z][a-z0-9]*(\\.[a-z][a-z0-9]*)*$")

    fun parse(input: List<PhiNodeInput>): PhiParse {
        val errors = mutableListOf<PhiError>()
        input.forEachIndexed { index, node -> errors += checkFields(index, node) }

        val byId = input.groupBy { it.id }
        byId.filterKeys { it.isNotEmpty() }.filterValues { it.size > 1 }.forEach { (id, copies) ->
            errors += PhiError(PhiError.DUPLICATE_ID, "nodes", "id \"$id\" is used ${copies.size} times")
        }

        val ids = input.map { it.id }.toSet()
        input.forEachIndexed { index, node ->
            if (node.id.isNotEmpty() && node.id in node.deps) {
                errors += PhiError(PhiError.SELF_DEP, "nodes[$index].deps", "\"${node.id}\" lists itself")
            }
            node.deps.filter { it !in ids && it.isNotEmpty() }.distinct().forEach { dep ->
                errors += PhiError(PhiError.UNKNOWN_DEP, "nodes[$index].deps", "\"$dep\" is not a node id")
            }
        }

        if (errors.isEmpty()) {
            val cycle = findCycle(input)
            if (cycle != null) {
                errors += PhiError(PhiError.CYCLE, "nodes", "cycle through " + cycle.joinToString(" to "))
            }
        }
        if (errors.isNotEmpty()) return PhiParse.Failed(errors)

        val nodes = input.map { node ->
            PhiNode(
                id = node.id,
                name = node.name.trim(),
                module = node.module,
                layer = PhiLayer.of(node.layer) ?: PhiLayer.ALGEBRAIC_SEED,
                heartbeats = node.heartbeats,
                exprBytes = node.exprBytes,
                deps = node.deps,
            )
        }
        return PhiParse.Ok(PhiGraph(nodes))
    }

    private fun checkFields(index: Int, node: PhiNodeInput): List<PhiError> {
        val out = mutableListOf<PhiError>()
        fun fail(field: String, why: String) {
            out += PhiError(PhiError.SCHEMA, "nodes[$index].$field", why)
        }
        if (!ID.matches(node.id)) fail("id", "must match ^[a-z0-9][a-z0-9._-]{0,63}$")
        if (node.name.trim().isEmpty() || node.name.trim().length > MAX_NAME) fail("name", "must hold 1 to $MAX_NAME characters")
        if (!MODULE.matches(node.module) || node.module.length > 96) fail("module", "must be dot-separated lowercase words")
        if (PhiLayer.of(node.layer) == null) fail("layer", "must be algebraic_seed or analytic_wave")
        if (node.heartbeats < 0 || node.heartbeats > MAX_COUNT) fail("heartbeats", "must be 0 to $MAX_COUNT")
        if (node.exprBytes < 0 || node.exprBytes > MAX_COUNT) fail("expr_bytes", "must be 0 to $MAX_COUNT")
        if (node.deps.size > MAX_DEPS) fail("deps", "must hold at most $MAX_DEPS ids")
        if (node.deps.size != node.deps.distinct().size) fail("deps", "must not repeat an id")
        node.deps.filterNot { ID.matches(it) }.forEach { fail("deps", "\"$it\" is not a valid id") }
        return out
    }

    /** A depth-first search for one cycle, as a path from the repeated node to itself. */
    private fun findCycle(input: List<PhiNodeInput>): List<String>? {
        val deps = input.associate { it.id to it.deps.filter { dep -> dep != it.id } }
        val done = mutableSetOf<String>()
        val path = ArrayDeque<String>()

        fun walk(id: String): List<String>? {
            val at = path.indexOf(id)
            if (at >= 0) return path.drop(at) + id
            if (id in done) return null
            path.addLast(id)
            for (dep in deps[id].orEmpty()) {
                val found = walk(dep)
                if (found != null) return found
            }
            path.removeLast()
            done += id
            return null
        }

        for (id in deps.keys) {
            val found = walk(id)
            if (found != null) return found
        }
        return null
    }
}
