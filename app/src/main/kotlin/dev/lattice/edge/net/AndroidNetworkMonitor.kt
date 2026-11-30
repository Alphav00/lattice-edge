package dev.lattice.edge.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.lattice.edge.router.NetworkMonitor

class AndroidNetworkMonitor(ctx: Context) : NetworkMonitor {
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)

    override fun isOnline(): Boolean {
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}
