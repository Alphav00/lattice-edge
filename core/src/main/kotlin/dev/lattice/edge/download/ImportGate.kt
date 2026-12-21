package dev.lattice.edge.download

import kotlinx.coroutines.sync.Mutex

/**
 * Lets one model import run at a time. A GGUF import sweeps stale *.gguf.import part files when it
 * starts, so a second import started while the first is still copying deleted the first one's part
 * file, and two picks of the same name wrote into the same part file. A second pick now gets [BUSY]
 * instead of racing the first.
 */
class ImportGate {
    private val lock = Mutex()

    val busy: Boolean get() = lock.isLocked

    /** Runs [block] when no other import is running and returns true; returns false without running it otherwise. */
    suspend fun runIfIdle(block: suspend () -> Unit): Boolean {
        if (!lock.tryLock()) return false
        try {
            block()
        } finally {
            lock.unlock()
        }
        return true
    }

    companion object {
        const val BUSY = "Another import is still running. Wait for it to finish, then try again."
    }
}
