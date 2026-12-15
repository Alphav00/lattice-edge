package dev.lattice.edge.debug

import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.mcp.McpRegistry
import dev.lattice.edge.mcp.McpToolCallResult
import dev.lattice.edge.screen.ScreenRedactor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Opt-in debug stream (Connections > Share activity log). While the switch is on, every
 * [intervalMs] it takes the oldest unsent [DebugLog] events (at most [maxBatch]), redacts each line
 * with [ScreenRedactor.redactLine] and sends them as one `tools/call` with `{"text": "<one event
 * per line>"}` through [McpRegistry.sendDebugText].
 *
 * Events that were already in the log when sharing was turned on are not sent: only new entries go.
 * A failed send leaves the batch unsent for the next tick. After [FAILURE_LIMIT] consecutive
 * failures it turns the switch off and reports the reason once through [notify].
 */
class DebugStreamCollector(
    private val debugLog: DebugLog,
    private val registry: McpRegistry,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    private val intervalMs: Long = 5_000L,
    private val maxBatch: Int = 50,
    private val notify: (String) -> Unit = {},
) {
    private data class Share(val on: Boolean, val serverId: String, val tool: String)

    private val lock = Any()
    private var last: Share? = null
    private var seen: MutableSet<String> = HashSet()
    private var failures = 0
    private val tickRunning = AtomicBoolean(false)

    init {
        scope.launch {
            while (isActive) {
                delay(intervalMs)
                tick()
            }
        }
    }

    private fun keyOf(event: DebugEvent): String =
        "${event.atMillis}|${event.kind}|${event.engine.orEmpty()}|${event.durationMs ?: ""}|${event.detail}"

    private fun currentKeys(): Set<String> = debugLog.events.value.mapTo(HashSet(), ::keyOf)

    /** One collector pass: read settings, pick the oldest unsent events, send one batch. */
    internal suspend fun tick() {
        if (!tickRunning.compareAndSet(false, true)) return
        try {
            val snapshot = runCatching { settings.snapshot() }.getOrNull() ?: return
            val share = Share(snapshot.debugShareOn, snapshot.debugShareServerId, snapshot.debugShareTool)
            val ready = synchronized(lock) {
                if (share != last) {
                    last = share
                    failures = 0
                    // Only events logged from now on are shared: existing history stays on the phone.
                    seen = HashSet(currentKeys())
                }
                share.on && share.serverId.isNotBlank() && share.tool.isNotBlank()
            }
            if (!ready) return
            val pending = synchronized(lock) {
                debugLog.events.value.sortedBy { it.atMillis }.filter { keyOf(it) !in seen }
            }
            if (pending.isEmpty()) return
            val batch = pending.take(maxBatch)
            val text = batch.joinToString("\n") { ScreenRedactor.redactLine(DebugLog.line(it)) }
            when (val result = registry.sendDebugText(share.serverId, share.tool, text)) {
                is McpToolCallResult.Success -> synchronized(lock) {
                    failures = 0
                    val keys = batch.mapTo(HashSet(), ::keyOf)
                    seen += keys
                    // Keep the set small: only keys still in the ring buffer or just sent.
                    val live = currentKeys()
                    seen = (seen intersect live).toMutableSet().also { it += keys }
                }
                is McpToolCallResult.Failure -> {
                    val count = synchronized(lock) { ++failures }
                    if (count >= FAILURE_LIMIT) {
                        synchronized(lock) { failures = 0 }
                        settings.setDebugShare(false, share.serverId, share.tool)
                        notify("Activity log sharing stopped: ${result.message}")
                    }
                }
            }
        } finally {
            tickRunning.set(false)
        }
    }

    companion object {
        const val FAILURE_LIMIT = 3
    }
}
