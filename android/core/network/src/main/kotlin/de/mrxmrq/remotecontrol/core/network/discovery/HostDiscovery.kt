package de.mrxmrq.remotecontrol.core.network.discovery

import kotlinx.coroutines.flow.Flow

/** Finds hosts in the local network. */
interface HostDiscovery {
    /**
     * Hosts currently visible, sorted by name, one entry per host id.
     * Discovery runs only while the flow is collected.
     */
    val hosts: Flow<List<DiscoveredHost>>
}
