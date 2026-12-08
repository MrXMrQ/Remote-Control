package de.mrxmrq.remotecontrol.core.protocol

/** Constants from docs/PROTOCOL.md. */
object Protocol {
    const val VERSION = 1

    /** Control and bulk over TCP, motion over UDP. */
    const val PORT = 47820

    const val MDNS_SERVICE_TYPE = "_remotecontrol._tcp.local."

    /** Size of a motion packet on UDP in bytes. */
    const val MOTION_PACKET_SIZE = 52

    /** Largest frame on the control connection in bytes. */
    const val MAX_CONTROL_FRAME = 64 * 1024

    /** A side that has sent nothing for this long sends `core.ping`. */
    const val PING_AFTER_MS = 5_000

    /** A side that has received nothing for this long closes the connection. */
    const val RECEIVE_TIMEOUT_MS = 15_000
}
