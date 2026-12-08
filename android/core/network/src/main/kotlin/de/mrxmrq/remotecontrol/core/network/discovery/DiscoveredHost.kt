package de.mrxmrq.remotecontrol.core.network.discovery

import de.mrxmrq.remotecontrol.core.protocol.Protocol
import java.net.InetAddress

/** A host found in the local network. */
data class DiscoveredHost(
    /** Host `fp` as lowercase hex. Stable across restarts and IP changes. */
    val id: String,
    /** Instance name, the Windows computer name. */
    val name: String,
    /** IPv4 addresses first. */
    val addresses: List<InetAddress>,
    val tcpPort: Int,
    val udpPort: Int,
    val protocolVersion: Int
) {
    val isCompatible: Boolean get() = protocolVersion == Protocol.VERSION
}
