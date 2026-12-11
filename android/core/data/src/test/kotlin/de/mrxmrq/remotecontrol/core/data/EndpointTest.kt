package de.mrxmrq.remotecontrol.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EndpointTest {
    @Test
    fun roundTrips() {
        val ipv4 = Endpoint("192.168.178.20", 47820)
        val ipv6 = Endpoint("fe80::1%wlan0", 47820)

        assertEquals(ipv4, Endpoint.decode(ipv4.encode()))
        assertEquals(ipv6, Endpoint.decode(ipv6.encode()))
    }

    @Test
    fun rejectsInvalidValues() {
        assertNull(Endpoint.decode(""))
        assertNull(Endpoint.decode("47820"))
        assertNull(Endpoint.decode("0 192.168.178.20"))
        assertNull(Endpoint.decode("70000 192.168.178.20"))
        assertNull(Endpoint.decode("47820 pc-marvin.local"))
    }
}
