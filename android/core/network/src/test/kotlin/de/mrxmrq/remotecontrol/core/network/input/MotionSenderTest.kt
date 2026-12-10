package de.mrxmrq.remotecontrol.core.network.input

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Test

class MotionSenderTest {
    private val key = ByteArray(32) { (it * 7).toByte() }

    @Test
    fun sendsRunningTotalsInSequence() {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { host ->
            host.soTimeout = 2_000
            val sender = MotionSender(connectedTo(host), 42, key)
            try {
                sender.motion(1f, 2f, 0f, 0f, 10)
                val first = receive(host)
                sender.motion(0.5f, -4f, 0f, 3f, 20)
                val second = receive(host)

                assertEquals(1, first.seq)
                assertEquals(256, first.x)
                assertEquals(512, first.y)
                assertEquals(2, second.seq)
                assertEquals(384, second.x)
                assertEquals(-512, second.y)
                assertEquals(768, second.scrollY)
                assertEquals(20, second.timeUs)
                assertEquals(2L, sender.lastSeq)
            } finally {
                sender.close()
            }
        }
    }

    @Test
    fun rekeyStartsOver() {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { host ->
            host.soTimeout = 2_000
            val sender = MotionSender(connectedTo(host), 1, ByteArray(32))
            try {
                sender.motion(5f, 0f, 0f, 0f, 1)
                receive(host, ByteArray(32))
                sender.rekey(2, key)
                sender.motion(1f, 0f, 0f, 0f, 2)
                val packet = receive(host)
                assertEquals(2, packet.sessionId)
                assertEquals(1, packet.seq)
                assertEquals(256, packet.x)
            } finally {
                sender.close()
            }
        }
    }

    private fun connectedTo(host: DatagramSocket) = DatagramSocket().apply {
        connect(InetSocketAddress(host.localAddress, host.localPort))
    }

    private class Received(
        val sessionId: Int,
        val seq: Int,
        val timeUs: Long,
        val x: Int,
        val y: Int,
        val scrollY: Int
    )

    /** Decrypts like the host does. */
    private fun receive(host: DatagramSocket, key: ByteArray = this.key): Received {
        val buffer = ByteArray(100)
        val datagram = DatagramPacket(buffer, buffer.size)
        host.receive(datagram)
        assertEquals(52, datagram.length)
        val header = ByteBuffer.wrap(buffer, 0, 12)
        header.position(4)
        val sessionId = header.int
        val seq = header.int
        val nonce = ByteBuffer.allocate(12).putInt(1).putInt(0).putInt(seq).array()
        val cipher = Cipher.getInstance("ChaCha20-Poly1305")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce))
        cipher.updateAAD(buffer, 0, 12)
        val plain = ByteBuffer.wrap(cipher.doFinal(buffer, 12, 40))
        val timeUs = plain.long
        val x = plain.int
        val y = plain.int
        plain.int
        return Received(sessionId, seq, timeUs, x, y, plain.int)
    }
}
