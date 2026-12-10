package de.mrxmrq.remotecontrol.core.crypto

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.math.ec.rfc7748.X25519

/**
 * CPace (CPACE-X25519-SHA512) from draft-irtf-cfrg-cpace, initiator-responder mode.
 * The app is the initiator A, see docs/PROTOCOL.md (Pairing). ADa and ADb stay empty.
 */
object Cpace {
    const val SHARE_SIZE = 32
    const val TAG_SIZE = 64

    private val DSI = "CPace255".encodeToByteArray()
    private const val HASH_BLOCK = 128 // SHA-512 input block size
    private val P = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
    private val A = BigInteger.valueOf(486662)
    private val TWO = BigInteger.valueOf(2)
    private val Z = TWO // non-square for Elligator 2 on Curve25519
    private val random = SecureRandom()

    fun random(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    fun prependLen(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var length = data.size
        do {
            out.write((length and 0x7F) or (if (length >= 128) 0x80 else 0))
            length = length ushr 7
        } while (length != 0)
        out.write(data)
        return out.toByteArray()
    }

    fun lvCat(vararg parts: ByteArray): ByteArray =
        parts.fold(ByteArray(0)) { acc, part -> acc + prependLen(part) }

    fun generatorString(prs: ByteArray, ci: ByteArray, sid: ByteArray): ByteArray {
        val zpad = maxOf(0, HASH_BLOCK - 1 - prependLen(prs).size - prependLen(DSI).size)
        return lvCat(DSI, prs, ByteArray(zpad), ci, sid)
    }

    fun calculateGenerator(prs: ByteArray, ci: ByteArray, sid: ByteArray): ByteArray {
        val digest = sha512(generatorString(prs, ci, sid)).copyOf(32)
        digest[31] = (digest[31].toInt() and 0x7F).toByte()
        return encode(elligator2(decode(digest)))
    }

    /** X25519; throws [CpaceException] where the draft returns the neutral element. */
    fun scalarMultVfy(scalar: ByteArray, point: ByteArray): ByteArray {
        require(scalar.size == 32 && point.size == SHARE_SIZE) { "Wrong size" }
        val result = ByteArray(32)
        if (!X25519.calculateAgreement(scalar, 0, point, 0, result, 0)) {
            throw CpaceException("Invalid share")
        }
        return result
    }

    fun transcriptIr(ya: ByteArray, ada: ByteArray, yb: ByteArray, adb: ByteArray): ByteArray =
        lvCat(ya, ada) + lvCat(yb, adb)

    fun isk(sid: ByteArray, k: ByteArray, transcript: ByteArray): ByteArray =
        sha512(lvCat(DSI + "_ISK".encodeToByteArray(), sid, k) + transcript)

    /** Explicit key confirmation as suggested in the draft (Key confirmation). */
    fun confirmationTag(sid: ByteArray, isk: ByteArray, share: ByteArray): ByteArray {
        val macKey = sha512("CPaceMac".encodeToByteArray() + sid + isk)
        val mac = Mac.getInstance("HmacSHA512")
        mac.init(SecretKeySpec(macKey, "HmacSHA512"))
        return mac.doFinal(lvCat(share, ByteArray(0)))
    }

    /** Elligator 2 map to a u coordinate on Curve25519 (RFC 9380, Montgomery form). */
    internal fun elligator2(r: BigInteger): BigInteger {
        val v = (A.negate() * (BigInteger.ONE + Z * r * r).modInverseOrZero()).mod(P)
        val epsilon = (v * v * v + A * v * v + v).mod(P).modPow((P - BigInteger.ONE) / TWO, P)
        return (epsilon * v - (BigInteger.ONE - epsilon) * A * TWO.modInverse(P)).mod(P)
    }

    private fun BigInteger.modInverseOrZero(): BigInteger =
        mod(P).let { if (it.signum() == 0) it else it.modInverse(P) }

    private fun decode(littleEndian: ByteArray) = BigInteger(1, littleEndian.reversedArray())

    private fun encode(value: BigInteger): ByteArray {
        val bigEndian = value.toByteArray()
        val littleEndian = ByteArray(32)
        bigEndian.reversedArray().copyInto(littleEndian, endIndex = minOf(32, bigEndian.size))
        return littleEndian
    }

    private fun sha512(data: ByteArray) = MessageDigest.getInstance("SHA-512").digest(data)
}

class CpaceException(message: String) : Exception(message)

/** Side A of a CPace run. Create it with the code, send [share], then call [finish]. */
class CpaceInitiator(
    prs: ByteArray,
    ci: ByteArray,
    private val sid: ByteArray,
    private val scalar: ByteArray = Cpace.random(32)
) {
    val share: ByteArray = Cpace.scalarMultVfy(scalar, Cpace.calculateGenerator(prs, ci, sid))

    /**
     * Takes the host's share Yb and tag Tb. Returns the tag Ta for `pair.confirm`, or null if
     * the host used another code or sent an invalid share.
     */
    fun finish(peerShare: ByteArray, peerTag: ByteArray): ByteArray? {
        val k = try {
            Cpace.scalarMultVfy(scalar, peerShare)
        } catch (e: CpaceException) {
            return null
        }
        val isk = Cpace.isk(
            sid,
            k,
            Cpace.transcriptIr(share, ByteArray(0), peerShare, ByteArray(0))
        )
        val expected = Cpace.confirmationTag(sid, isk, peerShare)
        if (!MessageDigest.isEqual(expected, peerTag)) return null
        return Cpace.confirmationTag(sid, isk, share)
    }
}
