package de.mrxmrq.remotecontrol.core.crypto

import java.security.MessageDigest
import java.security.SecureRandom

/** Commitment and 6 digit code, see docs/PROTOCOL.md (Pairing). */
object PairingCode {
    const val NONCE_SIZE = 32

    private val random = SecureRandom()

    fun nonce(): ByteArray = ByteArray(NONCE_SIZE).also(random::nextBytes)

    /** `C = SHA-256("rc-pair-commit-v1" || fp_h || fp_a || nh)` */
    fun commitment(hostFp: ByteArray, appFp: ByteArray, hostNonce: ByteArray): ByteArray =
        sha256("rc-pair-commit-v1", hostFp, appFp, hostNonce)

    /** The code both screens show, always 6 digits. */
    fun code(
        hostFp: ByteArray,
        appFp: ByteArray,
        hostNonce: ByteArray,
        appNonce: ByteArray
    ): String {
        val digest = sha256("rc-pair-code-v1", hostFp, appFp, hostNonce, appNonce)
        val value = ((digest[0].toLong() and 0xFF) shl 24) or
            ((digest[1].toLong() and 0xFF) shl 16) or
            ((digest[2].toLong() and 0xFF) shl 8) or
            (digest[3].toLong() and 0xFF)
        return (value % 1_000_000).toString().padStart(6, '0')
    }

    private fun sha256(label: String, vararg parts: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(label.encodeToByteArray())
        parts.forEach(digest::update)
        return digest.digest()
    }
}
