package de.mrxmrq.remotecontrol.core.network.input

import de.mrxmrq.remotecontrol.core.protocol.Protocol
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket

/**
 * Sends pointer motion over UDP, see docs/PROTOCOL.md (Motion over UDP).
 *
 * [motion] adds to the running totals and queues one packet with the next `seq`. A dedicated
 * thread encrypts and sends it, so the UI thread never waits for the network. If that thread
 * falls behind, only the newest packet is sent; no motion is lost, because packets carry totals.
 */
class MotionSender(private val socket: DatagramSocket, sessionId: Int, key: ByteArray) : Closeable {
    private val lock = Object()

    // Guarded by lock.
    private var sessionId = sessionId
    private var packet = MotionPacket(key)
    private var seq = 0L
    private var x = 0.0
    private var y = 0.0
    private var scrollX = 0.0
    private var scrollY = 0.0
    private var queued: Queued? = null
    private var closed = false

    private val thread = Thread(::run, "rc-motion").apply {
        isDaemon = true
        priority = Thread.MAX_PRIORITY
        start()
    }

    /** `seq` of the newest queued packet, 0 if none. Used as `after` in `pointer.button`. */
    val lastSeq: Long get() = synchronized(lock) { seq }

    /** True once `seq` gets close to its limit; the session must be rekeyed with [rekey]. */
    val needsRekey: Boolean get() = synchronized(lock) { seq >= REKEY_AT }

    /** Adds motion and scroll in dp and queues a packet. [timeUs] is a monotonic clock. */
    fun motion(dx: Float, dy: Float, dScrollX: Float, dScrollY: Float, timeUs: Long) {
        synchronized(lock) {
            if (closed || seq >= MAX_SEQ) return
            x += dx * UNITS_PER_DP
            y += dy * UNITS_PER_DP
            scrollX += dScrollX * UNITS_PER_DP
            scrollY += dScrollY * UNITS_PER_DP
            seq++
            queued = Queued(
                packet,
                sessionId,
                seq.toInt(),
                timeUs,
                x.wrap(),
                y.wrap(),
                scrollX.wrap(),
                scrollY.wrap()
            )
            lock.notify()
        }
    }

    /** Switches to a new session from `session.rekey`. Totals and `seq` start again at 0. */
    fun rekey(sessionId: Int, key: ByteArray) {
        val next = MotionPacket(key)
        synchronized(lock) {
            this.sessionId = sessionId
            packet = next
            seq = 0
            x = 0.0
            y = 0.0
            scrollX = 0.0
            scrollY = 0.0
        }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            lock.notify()
        }
        socket.close()
    }

    private fun run() {
        val buffer = ByteArray(Protocol.MOTION_PACKET_SIZE)
        val datagram = DatagramPacket(buffer, buffer.size)
        while (true) {
            val next = synchronized(lock) {
                while (queued == null && !closed) lock.wait()
                if (closed) return
                queued.also { queued = null }
            } ?: continue
            next.packet.seal(
                next.sessionId,
                next.seq,
                next.timeUs,
                next.x,
                next.y,
                next.scrollX,
                next.scrollY,
                buffer
            )
            try {
                socket.send(datagram)
            } catch (e: IOException) {
                // Lost like any UDP packet; the next one carries the motion. Ends when closed.
                if (socket.isClosed) return
            }
        }
    }

    private class Queued(
        val packet: MotionPacket,
        val sessionId: Int,
        val seq: Int,
        val timeUs: Long,
        val x: Int,
        val y: Int,
        val scrollX: Int,
        val scrollY: Int
    )

    companion object {
        /** Motion values are sent in 1/256 dp. */
        const val UNITS_PER_DP = 256.0

        /** Largest `seq` the protocol allows, 2^32 − 2. */
        const val MAX_SEQ = 0xFFFF_FFFEL

        /** Rekey well before [MAX_SEQ]; at 240 packets per second this is after about 200 days. */
        const val REKEY_AT = 0xFFF0_0000L

        /** Running totals wrap like 32 bit integers; the host computes differences the same way. */
        private fun Double.wrap(): Int = toLong().toInt()
    }
}
