package de.mrxmrq.remotecontrol.core.crypto

import java.security.MessageDigest

/** `fp` from the protocol: SHA-256 of a certificate in DER encoding. */
fun fingerprint(certDer: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(certDer)

private const val HEX = "0123456789abcdef"

fun ByteArray.toHex(): String = buildString(size * 2) {
    for (byte in this@toHex) {
        append(HEX[(byte.toInt() shr 4) and 0xF])
        append(HEX[byte.toInt() and 0xF])
    }
}

/** Parses lowercase or uppercase hex. Throws [IllegalArgumentException] on bad input. */
fun String.hexToBytes(): ByteArray {
    require(length % 2 == 0) { "Odd number of hex digits" }
    return ByteArray(length / 2) { i ->
        val high = Character.digit(this[2 * i], 16)
        val low = Character.digit(this[2 * i + 1], 16)
        require(high >= 0 && low >= 0) { "Not a hex string" }
        ((high shl 4) or low).toByte()
    }
}
