package de.mrxmrq.remotecontrol.core.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Test vectors from draft-irtf-cfrg-cpace (X25519, SHA-512) and docs/PROTOCOL.md. */
class CpaceTest {
    private val ci = "0b415f696e69746961746f720b425f726573706f6e646572".hexToBytes()
    private val sid = "7e4b4791d6a8ef019b936c79fb7f2c57".hexToBytes()
    private val ya = "21b4f4bd9e64ed355c3eb676a28ebedaf6d8f17bdc365995b319097153044080".hexToBytes()
    private val yb = "848b0779ff415f0af4ea14df9dd1d3c29ac41d836c7808896c4eba19c51ac40a".hexToBytes()
    private val s = "af46e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449aff".hexToBytes()

    @Test
    fun stringUtilities() {
        assertEquals("00", Cpace.prependLen(ByteArray(0)).toHex())
        assertEquals("8001", Cpace.prependLen(ByteArray(128)).copyOf(2).toHex())
        val parts = listOf("1234", "5", "", "678").map { it.encodeToByteArray() }
        assertEquals("043132333401350003363738", Cpace.lvCat(*parts.toTypedArray()).toHex())
    }

    @Test
    fun draftVectors() {
        val g = Cpace.calculateGenerator("Password".encodeToByteArray(), ci, sid)
        assertEquals("d04bf6d41f6a289632a2e929fa29bebd51092512a7829fdde7d314b62f05a73f", g.toHex())
        val shareA = Cpace.scalarMultVfy(ya, g)
        val shareB = Cpace.scalarMultVfy(yb, g)
        assertEquals(
            "1d13c89278cdadd826f6d8d7f887701430f8380ddc17611cdd6dc989ce0c9f32",
            shareA.toHex()
        )
        assertEquals(
            "248cccf6d5cdc3646f0ad593f9e6cef4e69d4945f8372e623512ecea32185623",
            shareB.toHex()
        )
        val k = Cpace.scalarMultVfy(ya, shareB)
        assertArrayEquals(k, Cpace.scalarMultVfy(yb, shareA))
        val transcript = Cpace.transcriptIr(
            shareA,
            "ADa".encodeToByteArray(),
            shareB,
            "ADb".encodeToByteArray()
        )
        assertEquals(
            "6e19b875f7a561d6b3ca3dbb9ef42ac55de3e717881018204b8922b4d5e53bb2" +
                "aa82c300bea7b65d2b671da71922ddf6472301b79bc270adfa8bf413285f2263",
            Cpace.isk(sid, k, transcript).toHex()
        )
    }

    @Test
    fun lowOrderPointsAbort() {
        listOf(
            "0000000000000000000000000000000000000000000000000000000000000000",
            "0100000000000000000000000000000000000000000000000000000000000000",
            "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800",
            "5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157",
            "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f"
        ).forEach { point ->
            val result = runCatching { Cpace.scalarMultVfy(s, point.hexToBytes()) }
            assert(result.exceptionOrNull() is CpaceException) { "No abort for $point" }
        }
    }

    @Test
    fun nonCanonicalPoints() {
        assertEquals(
            "d8e2c776bbacd510d09fd9278b7edcd25fc5ae9adfba3b6e040e8d3b71b21806",
            Cpace.scalarMultVfy(
                s,
                "daffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff".hexToBytes()
            ).toHex()
        )
        assertEquals(
            "993c6ad11c4c29da9a56f7691fd0ff8d732e49de6250b6c2e80003ff4629a175",
            Cpace.scalarMultVfy(
                s,
                "4c9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f11d7".hexToBytes()
            ).toHex()
        )
    }

    @Test
    fun pairingVectorsFromProtocolSpec() {
        val ci = PairingCode.channelId(
            appFp = ByteArray(32) {
                0x22
            },
            hostFp = ByteArray(32) { 0x11 }
        )
        val sid = ByteArray(16) { 0x33 } + ByteArray(16) { 0x44 }
        val app = CpaceInitiator("123456".encodeToByteArray(), ci, sid, ya)
        assertEquals(
            "e24d31e426bf9408f4bfb8fe645717070c14fab4df616e87e6901e4273659228",
            app.share.toHex()
        )
        val hostShare =
            "9ddac6e303cd71983326182d09d6cd31111fbeb0e437a92a4074223c86ef992f".hexToBytes()
        val hostTag = (
            "0bc297cac1d187b5a2067f1ab93ce5e88cbdee4de93d15628f7b4102070b589d" +
                "1da53ad7cf302cb5f0a18800c06368f5306378237fd07167e97093ee3e577271"
            ).hexToBytes()
        val tag = app.finish(hostShare, hostTag)
        assertNotNull(tag)
        assertEquals(
            "a177321f81114e1b08931bf9ef9e4274e6eb1e5b45c5c3a71ab94bdceb9d0a1c" +
                "ee75c474ec63f5d5894fc7883b6cc50e58c6e24e109e4316fdfd2aff4db0cb8b",
            tag!!.toHex()
        )

        val wrong = CpaceInitiator("123457".encodeToByteArray(), ci, sid, ya)
        assertNull(wrong.finish(hostShare, hostTag))
    }

    @Test
    fun codeFormat() {
        assert(PairingCode.isValid("012345"))
        assert(!PairingCode.isValid("12345"))
        assert(!PairingCode.isValid("12a456"))
    }
}
