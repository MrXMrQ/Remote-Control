package de.mrxmrq.remotecontrol.core.protocol

import java.io.DataInputStream
import java.io.OutputStream

/** TCP frames, see docs/PROTOCOL.md (Framing). */
object Frame {
    const val JSON: Int = 0x01
    const val BINARY: Int = 0x02
}

/** Writes [message] as one JSON frame. Does not flush. */
fun OutputStream.writeMessage(message: Message) {
    val payload = message.toJson().encodeToByteArray()
    val length = payload.size + 1
    write(
        byteArrayOf(
            (length ushr 24).toByte(),
            (length ushr 16).toByte(),
            (length ushr 8).toByte(),
            length.toByte(),
            Frame.JSON.toByte()
        )
    )
    write(payload)
}

/**
 * Reads frames until a JSON message arrives. Frames of other types are skipped.
 * Throws [java.io.EOFException] when the peer closed the connection.
 */
fun DataInputStream.readMessage(maxSize: Int = Protocol.MAX_CONTROL_FRAME): Message {
    while (true) {
        val length = readInt().toLong() and 0xFFFF_FFFFL
        if (length == 0L) throw ProtocolError("invalid_message", "empty frame")
        if (length >
            maxSize
        ) {
            throw ProtocolError("invalid_message", "frame of $length bytes is too large")
        }
        val frame = ByteArray(length.toInt())
        readFully(frame)
        if (frame[0].toInt() == Frame.JSON) {
            return Message.fromJson(frame.decodeToString(1, frame.size))
        }
    }
}
