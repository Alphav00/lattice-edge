package dev.lattice.edge.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.lattice.edge.router.NetworkMonitor

class AndroidNetworkMonitor(ctx: Context) : NetworkMonitor {
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)

    // Polled from Status and read before network calls; a binder failure reads as offline, never as a crash (H7).
    override fun isOnline(): Boolean = runCatching {
        val network = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)
}
