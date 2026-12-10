package de.mrxmrq.remotecontrol.core.network.input

import de.mrxmrq.remotecontrol.core.protocol.Protocol
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Builds encrypted motion packets for one session key, see docs/PROTOCOL.md (Motion over UDP).
 * Not thread safe: used by one sender thread.
 * Uses the platform ChaCha20-Poly1305 (Conscrypt on Android, SunJCE in unit tests).
 */
class MotionPacket(key: ByteArray) {
    private val key = SecretKeySpec(key.copyOf(), "ChaCha20")
    private val cipher = chaCha20Poly1305()
    private val nonce = ByteArray(NONCE_SIZE)
    private val plain = ByteArray(PAYLOAD_SIZE)

    init {
        require(key.size == KEY_SIZE) { "key must be $KEY_SIZE bytes" }
        nonce.putInt(0, DIRECTION_APP_TO_HOST)
    }

    /**
     * Writes one packet into [out], which must hold [Protocol.MOTION_PACKET_SIZE] bytes.
     * [x], [y], [scrollX] and [scrollY] are running totals since session start in 1/256 dp.
     */
    fun seal(
        sessionId: Int,
        seq: Int,
        timeUs: Long,
        x: Int,
        y: Int,
        scrollX: Int,
        scrollY: Int,
        out: ByteArray
    ) {
        require(out.size >= Protocol.MOTION_PACKET_SIZE)
        out[0] = VERSION
        out[1] = KIND_MOTION
        out[2] = 0
        out[3] = 0
        out.putInt(4, sessionId)
        out.putInt(8, seq)

        plain.putLong(0, timeUs)
        plain.putInt(8, x)
        plain.putInt(12, y)
        plain.putInt(16, scrollX)
        plain.putInt(20, scrollY)

        nonce.putInt(8, seq)
        cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(nonce))
        cipher.updateAAD(out, 0, HEADER_SIZE)
        cipher.doFinal(plain, 0, PAYLOAD_SIZE, out, HEADER_SIZE)
    }

    companion object {
        const val KEY_SIZE = 32
        private const val VERSION: Byte = 1
        private const val KIND_MOTION: Byte = 1
        private const val HEADER_SIZE = 12
        private const val PAYLOAD_SIZE = 24
        private const val NONCE_SIZE = 12
        private const val DIRECTION_APP_TO_HOST = 1

        // Android (Conscrypt) and the JDK name the same cipher differently.
        private fun chaCha20Poly1305(): Cipher = try {
            Cipher.getInstance("ChaCha20/Poly1305/NoPadding")
        } catch (e: GeneralSecurityException) {
            Cipher.getInstance("ChaCha20-Poly1305")
        }
    }
}

private fun ByteArray.putInt(offset: Int, value: Int) {
    this[offset] = (value ushr 24).toByte()
    this[offset + 1] = (value ushr 16).toByte()
    this[offset + 2] = (value ushr 8).toByte()
    this[offset + 3] = value.toByte()
}

private fun ByteArray.putLong(offset: Int, value: Long) {
    putInt(offset, (value ushr 32).toInt())
    putInt(offset + 4, value.toInt())
}
