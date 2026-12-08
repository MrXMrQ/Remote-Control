package de.mrxmrq.remotecontrol.core.network.discovery

import java.net.Inet4Address
import java.net.InetAddress

private val HOST_ID = Regex("[0-9a-f]{64}")
private val PORTS = 1..65535

/**
 * Builds a host from its DNS-SD record, see docs/PROTOCOL.md (Discovery).
 * Returns null for records that are not a valid host announcement.
 */
internal fun parseHost(
    name: String,
    port: Int,
    addresses: List<InetAddress>,
    txt: Map<String, ByteArray?>
): DiscoveredHost? {
    val id = txt.text("id")?.lowercase()?.takeIf(HOST_ID::matches) ?: return null
    val version = txt.text("v")?.toIntOrNull() ?: return null
    if (port !in PORTS || addresses.isEmpty()) return null
    val udpPort = txt.text("udp")?.toIntOrNull()?.takeIf { it in PORTS } ?: port
    return DiscoveredHost(
        id = id,
        name = name,
        addresses = addresses.distinct().sortedBy { it !is Inet4Address },
        tcpPort = port,
        udpPort = udpPort,
        protocolVersion = version
    )
}

/** One entry per host id, sorted by name. A host on two interfaces shows up only once. */
internal fun Collection<DiscoveredHost>.toHostList(): List<DiscoveredHost> =
    distinctBy { it.id }.sortedBy { it.name.lowercase() }

private fun Map<String, ByteArray?>.text(key: String): String? = get(key)?.decodeToString()?.trim()
