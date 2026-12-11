package de.mrxmrq.remotecontrol.core.network.connectivity

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import java.net.Inet4Address
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * [NetworkMonitor] with ConnectivityManager. Only IPv4 addresses count: the host announces IPv4
 * only, and IPv6 privacy addresses change on their own every few hours.
 */
class AndroidNetworkMonitor(context: Context) : NetworkMonitor {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    override val network: Flow<LocalNetwork?> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            // Callbacks run one at a time on the ConnectivityManager thread.
            private var current: Network? = null

            // Follows onAvailable for every new default network, and fires on address changes.
            override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
                current = network
                val addresses = link.linkAddresses.mapNotNull { it.address as? Inet4Address }
                trySend(LocalNetwork(network.networkHandle, addresses.toSet()))
            }

            override fun onLost(network: Network) {
                // A switch to another network may report the old one as lost after the new one.
                if (network != current) return
                current = null
                trySend(null)
            }
        }
        connectivity.registerDefaultNetworkCallback(callback)
        awaitClose { connectivity.unregisterNetworkCallback(callback) }
    }.conflate().distinctUntilChanged()
}
