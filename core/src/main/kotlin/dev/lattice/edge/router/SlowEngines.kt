package dev.lattice.edge.router

import dev.lattice.edge.model.EngineId

/**
 * Engines that gave no first reply within their wait, per chat (#68, H8). For the next [turns] runs of the
 * same chat, [reorder] moves them behind the other on-device engines, so one slow engine does not cost the
 * full wait again on every turn. A run in which the engine answers clears it at once ([answered]).
 *
 * Only on-device engines move, and only among themselves: Open WebUI keeps its place, so a demotion never
 * sends a turn to the cloud that would otherwise have stayed on the phone. Thread-safe: the chat and the
 * keyboard share one Router.
 */
class SlowEngines(private val turns: Int = DEFAULT_TURNS) {
    private val left = mutableMapOf<String, MutableMap<EngineId, Int>>()

    /** [id] gave no first reply in chat [key]. */
    @Synchronized fun timedOut(key: String, id: EngineId) {
        left.getOrPut(key) { mutableMapOf() }[id] = turns
    }

    /** [id] answered in chat [key]: it is no longer demoted there. */
    @Synchronized fun answered(key: String, id: EngineId) {
        left[key]?.remove(id)
    }

    /**
     * [order] with the demoted on-device engines of chat [key] moved behind the other on-device ones, and
     * the engines that moved. Engines in [keep] stay where they are (for example Gemma on a turn that needs
     * tools, which Nano and GGUF cannot take). Counts one turn off every demotion of [key].
     */
    @Synchronized fun reorder(
        key: String,
        order: List<EngineId>,
        keep: Set<EngineId> = emptySet(),
    ): Pair<List<EngineId>, List<EngineId>> {
        val demoted = left[key] ?: return order to emptyList()
        val local = order.filter { it.local }
        val slow = local.filter { it in demoted && it !in keep }
        val result = if (slow.isEmpty() || slow.size == local.size) order else {
            val moved = (local - slow.toSet()) + slow
            val it = moved.iterator()
            order.map { id -> if (id.local) it.next() else id }
        }
        demoted.entries.removeAll { (_, n) -> n <= 1 }
        demoted.replaceAll { _, n -> n - 1 }
        if (demoted.isEmpty()) left.remove(key)
        val movedIds = if (result == order) emptyList() else slow
        return result to movedIds
    }

    companion object {
        /** How many later turns a slow engine stays behind the others, unless it answers sooner. */
        const val DEFAULT_TURNS = 5
    }
}
