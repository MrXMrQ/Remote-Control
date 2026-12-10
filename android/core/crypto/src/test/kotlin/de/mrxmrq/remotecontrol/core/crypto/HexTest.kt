package de.mrxmrq.remotecontrol.core.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class HexTest {
    @Test
    fun hex() {
        val bytes = byteArrayOf(0, 1, 0x7F, -1)
        assertEquals("00017fff", bytes.toHex())
        assertArrayEquals(bytes, "00017FFF".hexToBytes())
    }
}
