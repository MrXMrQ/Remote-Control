package de.mrxmrq.remotecontrol.core.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Test vectors from docs/PROTOCOL.md. */
class PairingCodeTest {
    private val hostFp = ByteArray(32) { 0x11 }
    private val appFp = ByteArray(32) { 0x22 }
    private val hostNonce = ByteArray(32) { 0x33 }
    private val appNonce = ByteArray(32) { 0x44 }

    @Test
    fun commitment() {
        assertEquals(
            "1da5f7d7d5aae7bc771a13efbfc20418e732cffb83924df4dd3212a52409bbbd",
            PairingCode.commitment(hostFp, appFp, hostNonce).toHex()
        )
    }

    @Test
    fun code() {
        assertEquals("761778", PairingCode.code(hostFp, appFp, hostNonce, appNonce))
    }

    @Test
    fun codeKeepsLeadingZeros() {
        val codes = (0 until 2000).map {
            PairingCode.code(hostFp, appFp, hostNonce, PairingCode.nonce())
        }
        assert(codes.all { it.length == 6 && it.all(Char::isDigit) })
    }

    @Test
    fun hex() {
        val bytes = byteArrayOf(0, 1, 0x7F, -1)
        assertEquals("00017fff", bytes.toHex())
        assertArrayEquals(bytes, "00017FFF".hexToBytes())
    }
}
