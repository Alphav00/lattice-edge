package dev.lattice.edge.tools

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Bridges "a tool with side effects wants to run" to the in-app confirm dialog.
 * If no app screen is visible (e.g. a notification reply), side-effect tools are refused.
 */
class ConfirmationBroker(private val timeoutMs: Long = 60_000) {
    data class Request(val id: Long, val tool: String, val summary: String) {
        internal val answer = CompletableDeferred<Boolean>()
    }

    private val ids = AtomicLong()
    private val visibleScreens = AtomicInteger()
    private val one = Mutex()
    private val _pending = MutableStateFlow<Request?>(null)
    val pending: StateFlow<Request?> = _pending.asStateFlow()

    fun uiVisible(visible: Boolean) {
        if (visible) visibleScreens.incrementAndGet() else visibleScreens.updateAndGet { maxOf(0, it - 1) }
    }

    suspend fun confirm(tool: String, summary: String): Boolean {
        if (visibleScreens.get() == 0) return false
        return one.withLock {
            val r = Request(ids.incrementAndGet(), tool, summary)
            _pending.value = r
            try {
                withTimeoutOrNull(timeoutMs) { r.answer.await() } ?: false
            } finally {
                _pending.value = null
            }
        }
    }

    fun answer(id: Long, allow: Boolean) {
        _pending.value?.takeIf { it.id == id }?.answer?.complete(allow)
    }
}
