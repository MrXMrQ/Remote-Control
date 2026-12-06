package de.mrxmrq.remotecontrol.core.protocol

/** Constants from docs/PROTOCOL.md. */
object Protocol {
    const val VERSION = 1

    /** Control and bulk over TCP, motion over UDP. */
    const val PORT = 47820

    const val MDNS_SERVICE_TYPE = "_remotecontrol._tcp.local."

    /** Size of a motion packet on UDP in bytes. */
    const val MOTION_PACKET_SIZE = 52
}
