package de.mrxmrq.remotecontrol.core.network.input

import de.mrxmrq.remotecontrol.core.crypto.hexToBytes
import de.mrxmrq.remotecontrol.core.protocol.Protocol
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class MotionPacketTest {
    @Test
    fun matchesProtocolTestVector() {
        val key = ByteArray(32) { it.toByte() }
        val out = ByteArray(Protocol.MOTION_PACKET_SIZE)
        MotionPacket(key).seal(0x01020304, 1, 1_000_000, 2560, -1280, 0, 0, out)
        val expected = (
            "010100000102030400000001e10ae50fffdb354439cfa96c5b1f73133fad60bc" +
                "6cb02f37d03d972d61beb468f6e59d4ab6350dd8"
            ).hexToBytes()
        assertArrayEquals(expected, out)
    }
}
