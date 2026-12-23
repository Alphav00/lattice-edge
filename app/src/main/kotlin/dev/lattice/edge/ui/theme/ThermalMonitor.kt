package dev.lattice.edge.ui.theme

import android.content.Context
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import dev.lattice.edge.power.ThermalPolicy
import dev.lattice.edge.power.ThermalTier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Abstraction over Android's [PowerManager] thermal status API so [ThermalMonitor] can be unit-tested
 * on the JVM without Robolectric.
 */
internal interface ThermalStatusSource {
    /** Reads the current OS thermal status code (matching `PowerManager.THERMAL_STATUS_*`). */
    fun currentStatus(): Int

    /** Registers [listener] to receive thermal status updates on [executor]. */
    fun addListener(executor: Executor, listener: (Int) -> Unit)

    /** Removes a previously registered [listener]. */
    fun removeListener(listener: (Int) -> Unit)
}

private class AndroidThermalStatusSource(
    private val powerManager: PowerManager,
) : ThermalStatusSource {
    private val lock = Any()
    private val mapped = HashMap<(Int) -> Unit, PowerManager.OnThermalStatusChangedListener>()

    override fun currentStatus(): Int = powerManager.currentThermalStatus

    override fun addListener(executor: Executor, listener: (Int) -> Unit) {
        val osListener = PowerManager.OnThermalStatusChangedListener { status -> listener(status) }
        synchronized(lock) { mapped[listener] = osListener }
        try {
            powerManager.addThermalStatusListener(executor, osListener)
        } catch (e: RuntimeException) {
            synchronized(lock) { mapped.remove(listener) }
            throw e
        }
    }

    override fun removeListener(listener: (Int) -> Unit) {
        val osListener = synchronized(lock) { mapped.remove(listener) } ?: return
        powerManager.removeThermalStatusListener(osListener)
    }
}

/**
 * App-level OS thermal status observer modeled on `SystemStabilityHook` in `:qa-harness`.
 *
 * Exposes read-only [tier] and [policy] flows so Compose loops and local model admission checks
 * share one consistent thermal signal. Calling [start] or [stop] multiple times is harmless;
 * failures from a missing or refusing [PowerManager] fall back cleanly to [ThermalTier.NONE].
 */
class ThermalMonitor internal constructor(
    private val source: ThermalStatusSource?,
    private val executorFactory: () -> ExecutorService = { Executors.newSingleThreadExecutor() },
) {
    constructor(context: Context) : this(
        source = context.applicationContext
            .getSystemService(PowerManager::class.java)
            ?.let(::AndroidThermalStatusSource),
    )

    private val lock = Any()
    private var active = false
    private var executor: ExecutorService? = null
    private var registeredListener: ((Int) -> Unit)? = null

    private val _tier = MutableStateFlow(ThermalTier.NONE)
    val tier: StateFlow<ThermalTier> = _tier.asStateFlow()

    private val _policy = MutableStateFlow(ThermalPolicy.NORMAL)
    val policy: StateFlow<ThermalPolicy> = _policy.asStateFlow()

    /** Begins listening for OS thermal status updates. Idempotent. */
    fun start() {
        val currentSource = source ?: return
        val callback: (Int) -> Unit = { status ->
            val shouldApply = synchronized(lock) { active }
            if (shouldApply) applyStatus(status)
        }
        val exec: ExecutorService
        synchronized(lock) {
            if (active) return
            active = true
            exec = executorFactory()
            executor = exec
            registeredListener = callback
        }

        val initial = runCatching { currentSource.currentStatus() }.getOrDefault(ThermalTier.NONE.osStatus)
        applyStatus(initial)

        val registered = runCatching { currentSource.addListener(exec, callback) }.isSuccess
        if (!registered) {
            synchronized(lock) {
                if (registeredListener === callback) {
                    registeredListener = null
                }
                executor?.shutdown()
                executor = null
                active = false
            }
            applyStatus(ThermalTier.NONE.osStatus)
        }
    }

    /** Stops listening and releases the executor. Idempotent; resets nothing if never started. */
    fun stop() {
        val listener: ((Int) -> Unit)?
        val exec: ExecutorService?
        synchronized(lock) {
            if (!active && registeredListener == null && executor == null) return
            active = false
            listener = registeredListener
            registeredListener = null
            exec = executor
            executor = null
        }
        if (listener != null) {
            runCatching { source?.removeListener(listener) }
        }
        runCatching { exec?.shutdown() }
    }

    private fun applyStatus(status: Int) {
        val nextTier = ThermalTier.fromOsStatus(status)
        _tier.value = nextTier
        _policy.value = ThermalPolicy.forTier(nextTier)
    }
}

/**
 * Current device [ThermalPolicy] inside Compose. Always returns [ThermalPolicy.NORMAL] in previews
 * and screenshot inspection mode so goldens stay deterministic.
 */
@Composable
fun rememberThermalPolicy(): ThermalPolicy {
    val context = LocalContext.current
    val inspection = LocalInspectionMode.current
    if (inspection) return ThermalPolicy.NORMAL
    val monitor = remember(context) { ThermalMonitor(context) }
    DisposableEffect(monitor) {
        monitor.start()
        onDispose { monitor.stop() }
    }
    val policy by monitor.policy.collectAsState()
    return policy
}
