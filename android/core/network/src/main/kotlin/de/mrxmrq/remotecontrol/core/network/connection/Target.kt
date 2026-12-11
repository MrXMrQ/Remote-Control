package de.mrxmrq.remotecontrol.core.network.connection

import de.mrxmrq.remotecontrol.core.data.PairedHost
import de.mrxmrq.remotecontrol.core.network.discovery.DiscoveredHost
import java.net.InetAddress

/** Where to try to reach a paired host. */
internal data class Target(
    val host: PairedHost,
    val addresses: List<InetAddress>,
    val port: Int,
    /** The address from the last connection, not from mDNS: it may be out of date. */
    val remembered: Boolean
)

/**
 * Connection targets for the [paired] hosts, in the order to try them.
 *
 * mDNS answers come first, as they are current. The address of the last connection follows
 * when mDNS reports nothing else, so the app can connect before mDNS answers at all.
 */
internal fun targets(paired: List<PairedHost>, found: List<DiscoveredHost>): List<Target> {
    val discovered = paired.mapNotNull { pin ->
        found.find { it.id == pin.id }?.let { Target(pin, it.addresses, it.tcpPort, false) }
    }
    val remembered = paired.mapNotNull { pin ->
        val endpoint = pin.lastEndpoint ?: return@mapNotNull null
        val address = runCatching { InetAddress.getByName(endpoint.address) }.getOrNull()
            ?: return@mapNotNull null
        val known = discovered.any {
            it.host.id == pin.id && it.port == endpoint.port && address in it.addresses
        }
        if (known) null else Target(pin, listOf(address), endpoint.port, true)
    }
    return discovered + remembered
}
