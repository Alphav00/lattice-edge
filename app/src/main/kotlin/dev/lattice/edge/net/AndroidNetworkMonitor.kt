package dev.lattice.edge.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import dev.lattice.edge.router.NetworkMonitor
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicBoolean

class AndroidNetworkMonitor(
    ctx: Context,
    onInvalidated: (LinkTransition) -> Unit = {},
    private val onDiagnosticEvent: ((kind: String, detail: String) -> Unit)? = null,
) : NetworkMonitor {
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val registered = AtomicBoolean(false)

    val tracker = NetworkLinkTracker(
        initial = NetworkLinkSnapshot.DISCONNECTED,
        onInvalidated = onInvalidated,
        onDiagnosticEvent = onDiagnosticEvent,
    )

    val linkState: StateFlow<NetworkLinkSnapshot> get() = tracker.state
    val linkIndicator: StateFlow<String> get() = tracker.indicator
    val validationGeneration: StateFlow<Long> get() = tracker.validationGeneration

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            tracker.onNetworkUpdate(readSnapshot(network), reason = "available")
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            tracker.onNetworkUpdate(snapshotOf(network, networkCapabilities), reason = "capabilities")
        }

        override fun onLost(network: Network) {
            tracker.onNetworkLost(network.networkHandle)
        }
    }

    /**
     * Registers a single default-network callback owned by [dev.lattice.edge.AppGraph].
     * Safe to call multiple times: duplicate registrations are ignored.
     */
    fun registerDefaultNetworkCallback(): Boolean {
        if (!registered.compareAndSet(false, true)) return false
        return runCatching {
            val active = cm?.activeNetwork
            if (active != null) {
                tracker.onNetworkUpdate(readSnapshot(active), reason = "initial")
            } else {
                tracker.onNetworkUpdate(NetworkLinkSnapshot.DISCONNECTED, reason = "initial")
            }
            cm?.registerDefaultNetworkCallback(callback)
                ?: throw IllegalStateException("ConnectivityManager unavailable")
            true
        }.getOrElse { error ->
            registered.set(false)
            runCatching {
                onDiagnosticEvent?.invoke(
                    NetworkLinkTracker.KIND_STATE,
                    "register_failed=${error.javaClass.simpleName}",
                )
            }
            false
        }
    }

    /** Unregisters the active default-network callback if registered. */
    fun unregisterNetworkCallback() {
        if (!registered.compareAndSet(true, false)) return
        runCatching { cm?.unregisterNetworkCallback(callback) }
    }

    // Reads the callback-tracked validated state when registered; falls back to safe polling before registration.
    // A binder failure reads as offline, never as a crash (H7).
    override fun isOnline(): Boolean =
        if (registered.get()) {
            tracker.state.value.isValidatedOnline
        } else {
            readSnapshot(cm?.activeNetwork).isValidatedOnline
        }

    private fun readSnapshot(network: Network?): NetworkLinkSnapshot = runCatching {
        if (network == null) return@runCatching NetworkLinkSnapshot.DISCONNECTED
        val caps = cm?.getNetworkCapabilities(network) ?: return@runCatching NetworkLinkSnapshot.DISCONNECTED
        snapshotOf(network, caps)
    }.getOrDefault(NetworkLinkSnapshot.DISCONNECTED)

    private fun snapshotOf(network: Network, caps: NetworkCapabilities): NetworkLinkSnapshot {
        val transport = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
            else -> NetworkTransport.OTHER
        }
        return NetworkLinkSnapshot(
            networkId = network.networkHandle,
            transport = transport,
            hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        )
    }
}
