package dev.lattice.edge.ime

import kotlinx.coroutines.Job
import java.util.concurrent.atomic.AtomicReference

/**
 * Who may clear the shared streaming flag (#290).
 *
 * A run can finish after a newer run has started: Cycle cancels the old job, and cancellation is
 * delivered later. The old run must not clear the flag the newer run set. [begin] records the owner;
 * [end] clears only when [me] is still that owner, as one atomic compare-and-set.
 */
class StreamingOwner {
    private val owner = AtomicReference<Job?>(null)

    fun begin(me: Job) {
        owner.set(me)
    }

    /** Ends [me]'s ownership. True when [me] was the owner, so the caller may clear the UI flag. */
    fun end(me: Job): Boolean = owner.compareAndSet(me, null)

    /** Drops ownership when the run is cancelled or replaced. */
    fun clear() {
        owner.set(null)
    }
}
