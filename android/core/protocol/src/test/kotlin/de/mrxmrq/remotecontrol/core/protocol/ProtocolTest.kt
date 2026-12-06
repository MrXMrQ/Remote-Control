package de.mrxmrq.remotecontrol.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class ProtocolTest {
    @Test
    fun matchesHost() {
        assertEquals(1, Protocol.VERSION)
        assertEquals(47820, Protocol.PORT)
        assertEquals("_remotecontrol._tcp.local.", Protocol.MDNS_SERVICE_TYPE)
        assertEquals(52, Protocol.MOTION_PACKET_SIZE)
    }
}
