package de.mrxmrq.remotecontrol.core.network.discovery

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HostRecordTest {
    private val id = "ab".repeat(32)
    private val v4 = InetAddress.getByName("192.168.1.20")
    private val v6 = InetAddress.getByName("fe80::1")

    private fun txt(vararg pairs: Pair<String, String>) =
        pairs.associate { (key, value) -> key to value.toByteArray() }

    @Test
    fun parsesAnnouncement() {
        val record = txt("v" to "1", "id" to id, "udp" to "47821")
        val host = parseHost("PC-MARVIN", 47820, listOf(v6, v4), record)!!
        assertEquals(id, host.id)
        assertEquals("PC-MARVIN", host.name)
        assertEquals(listOf(v4, v6), host.addresses)
        assertEquals(47820, host.tcpPort)
        assertEquals(47821, host.udpPort)
        assertEquals(true, host.isCompatible)
    }

    @Test
    fun udpPortDefaultsToTcpPort() {
        val host = parseHost("pc", 47820, listOf(v4), txt("v" to "1", "id" to id))!!
        assertEquals(47820, host.udpPort)
    }

    @Test
    fun rejectsForeignOrBrokenRecords() {
        assertNull(parseHost("pc", 47820, listOf(v4), txt("v" to "1")))
        assertNull(parseHost("pc", 47820, listOf(v4), txt("v" to "1", "id" to "xyz")))
        assertNull(parseHost("pc", 47820, listOf(v4), txt("id" to id)))
        assertNull(parseHost("pc", 47820, emptyList(), txt("v" to "1", "id" to id)))
        assertNull(parseHost("pc", 0, listOf(v4), txt("v" to "1", "id" to id)))
    }

    @Test
    fun newerProtocolIsIncompatible() {
        val host = parseHost("pc", 47820, listOf(v4), txt("v" to "2", "id" to id))!!
        assertEquals(false, host.isCompatible)
    }

    @Test
    fun listHasOneEntryPerIdSortedByName() {
        val a = parseHost("b-pc", 1, listOf(v4), txt("v" to "1", "id" to id))!!
        val b = a.copy(name = "b-pc (2)")
        val c = a.copy(id = "cd".repeat(32), name = "A-pc")
        assertEquals(listOf(c, a), listOf(a, b, c).toHostList())
    }
}
