package de.mrxmrq.remotecontrol.core.network.connectivity

import java.net.Inet4Address
import kotlinx.coroutines.flow.Flow

/** The network the phone uses by default, with its own IPv4 addresses in it. */
data class LocalNetwork(val handle: Long, val addresses: Set<Inet4Address>)

/** Watches the default network. */
interface NetworkMonitor {
    /**
     * The current default network, then each change: another network, a new IPv4 address in it,
     * or null when there is none. Watching runs only while the flow is collected.
     */
    val network: Flow<LocalNetwork?>
}
