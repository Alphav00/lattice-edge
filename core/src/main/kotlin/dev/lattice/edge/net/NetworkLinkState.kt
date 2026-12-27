package dev.lattice.edge.net

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Coarse transport classification for the default network link indicator. */
enum class NetworkTransport {
    NONE,
    WIFI,
    CELLULAR,
    OTHER,
}

/**
 * Immutable snapshot of the active default network and its validation state.
 * Connectivity is considered online only when both internet and validation capabilities hold.
 */
data class NetworkLinkSnapshot(
    val networkId: Long?,
    val transport: NetworkTransport,
    val hasInternet: Boolean,
    val validated: Boolean,
) {
    val isValidatedOnline: Boolean
        get() = networkId != null && hasInternet && validated

    /**
     * Compact link-state indicator label:
     * - `WIFI·VAL` when the active default network is Wi-Fi and validated.
     * - `CELL·VAL` when the active default network is cellular and validated.
     * - `NO·VAL` otherwise (disconnected, unvalidated, or non-Wi-Fi/cellular transport).
     */
    val indicator: String
        get() = when {
            !isValidatedOnline -> INDICATOR_NO_VAL
            transport == NetworkTransport.WIFI -> INDICATOR_WIFI_VAL
            transport == NetworkTransport.CELLULAR -> INDICATOR_CELL_VAL
            else -> INDICATOR_NO_VAL
        }

    companion object {
        const val INDICATOR_WIFI_VAL = "WIFI·VAL"
        const val INDICATOR_CELL_VAL = "CELL·VAL"
        const val INDICATOR_NO_VAL = "NO·VAL"

        val DISCONNECTED = NetworkLinkSnapshot(
            networkId = null,
            transport = NetworkTransport.NONE,
            hasInternet = false,
            validated = false,
        )
    }
}

/** Recorded transition between two default-network snapshots. */
data class LinkTransition(
    val previous: NetworkLinkSnapshot,
    val current: NetworkLinkSnapshot,
    val handoffInvalidated: Boolean,
    val reason: String,
    val generation: Long,
) {
    val isValidated: Boolean get() = current.isValidatedOnline
}

/**
 * Deterministic, thread-safe tracker for default-network handoff and validation transitions.
 *
 * Invalidation is gated on `NET_CAPABILITY_VALIDATED` transitions:
 * - Loss of validation on a previously validated default network invalidates the generation.
 * - Switching the default network ID while previously validated invalidates the generation.
 * - Changing transport across validated snapshots invalidates the generation.
 *
 * This tracker never replays ambiguous writes; it only advances [validationGeneration] and
 * notifies callers/diagnostics so higher layers can discard stale link assumptions.
 */
class NetworkLinkTracker(
    initial: NetworkLinkSnapshot = NetworkLinkSnapshot.DISCONNECTED,
    private val onInvalidated: (LinkTransition) -> Unit = {},
    private val onDiagnosticEvent: ((kind: String, detail: String) -> Unit)? = null,
) {
    private val lock = Any()
    private val _state = MutableStateFlow(initial)
    private val _indicator = MutableStateFlow(initial.indicator)
    private val _validationGeneration = MutableStateFlow(0L)

    val state: StateFlow<NetworkLinkSnapshot> = _state.asStateFlow()
    val indicator: StateFlow<String> = _indicator.asStateFlow()
    val validationGeneration: StateFlow<Long> = _validationGeneration.asStateFlow()

    fun onNetworkUpdate(snapshot: NetworkLinkSnapshot, reason: String = "capabilities"): LinkTransition? {
        val transition = synchronized(lock) {
            val previous = _state.value
            if (snapshot == previous) return@synchronized null

            val wasValidated = previous.isValidatedOnline
            val nowValidated = snapshot.isValidatedOnline
            val lostValidation = wasValidated && !nowValidated
            val networkChanged = previous.networkId != null &&
                snapshot.networkId != null &&
                previous.networkId != snapshot.networkId
            val transportChanged = wasValidated &&
                nowValidated &&
                previous.transport != snapshot.transport
            val invalidated = lostValidation || (wasValidated && networkChanged) || transportChanged

            val nextGen = if (invalidated) _validationGeneration.value + 1L else _validationGeneration.value
            _state.value = snapshot
            _indicator.value = snapshot.indicator
            _validationGeneration.value = nextGen

            LinkTransition(
                previous = previous,
                current = snapshot,
                handoffInvalidated = invalidated,
                reason = reason,
                generation = nextGen,
            )
        } ?: return null

        emit(transition)
        return transition
    }

    fun onNetworkLost(networkId: Long?): LinkTransition? {
        val currentId = synchronized(lock) { _state.value.networkId }
        if (networkId != null && currentId != null && networkId != currentId) {
            return null
        }
        return onNetworkUpdate(NetworkLinkSnapshot.DISCONNECTED, reason = "network_lost")
    }

    private fun emit(transition: LinkTransition) {
        val detail = "${transition.previous.indicator}->${transition.current.indicator} " +
            "net=${transition.previous.networkId ?: "none"}->${transition.current.networkId ?: "none"} " +
            "reason=${transition.reason} gen=${transition.generation} replay=none"
        if (transition.handoffInvalidated) {
            runCatching { onInvalidated(transition) }
            runCatching { onDiagnosticEvent?.invoke(KIND_HANDOFF_INVALIDATED, detail) }
        } else {
            runCatching { onDiagnosticEvent?.invoke(KIND_STATE, detail) }
        }
    }

    companion object {
        const val KIND_STATE = "net_state"
        const val KIND_HANDOFF_INVALIDATED = "net_handoff_invalidated"
    }
}
