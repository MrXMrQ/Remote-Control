package de.mrxmrq.remotecontrol.core.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class MessageTest {
    @Test
    fun roundTrip() {
        val message = Message(
            "pair.start",
            jsonData(
                "name" to "Pixel",
                "cert" to byteArrayOf(1, 2, 3)
            ),
            id = 7
        )
        val decoded = Message.fromJson(message.toJson())
        assertEquals(message, decoded)
        assertEquals("pair", decoded.namespace)
        assertArrayEquals(byteArrayOf(1, 2, 3), decoded.data.bytes("cert", 3))
        assertNull(decoded.data.bytes("cert", 32))
    }

    @Test
    fun matchesHostEncoding() {
        // Same bytes as Message.encode() on the host.
        val json = Message("core.error", jsonData("code" to "x"), re = 3).toJson()
        assertEquals("""{"type":"core.error","re":3,"data":{"code":"x"}}""", json)
        assertEquals("""{"type":"core.ping"}""", Message("core.ping").toJson())
    }

    @Test
    fun rejectsMalformed() {
        for (json in listOf(
            "[]",
            "{}",
            """{"type":"nodot"}""",
            """{"type":"a.b","data":1}""",
            "nope"
        )) {
            assertThrows(ProtocolError::class.java) { Message.fromJson(json) }
        }
    }

    @Test
    fun typedFields() {
        val data = Message.fromJson("""{"type":"a.b","data":{"n":1,"s":"1","b":true}}""").data
        assertEquals(1, data.int("n"))
        assertNull(data.int("s"))
        assertNull(data.int("b"))
        assertEquals("1", data.string("s"))
        assertNull(data.string("n"))
        assertEquals(true, data.boolean("b"))
    }

    @Test
    fun framing() {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0, 0, 0, 3, Frame.BINARY.toByte(), 9, 9)) // skipped
        out.writeMessage(Message("core.ping"))
        val input = DataInputStream(ByteArrayInputStream(out.toByteArray()))
        assertEquals("core.ping", input.readMessage().type)
        assertThrows(EOFException::class.java) { input.readMessage() }
    }

    @Test
    fun rejectsLargeFrames() {
        val input = DataInputStream(ByteArrayInputStream(byteArrayOf(0x7F, 0, 0, 0, 1)))
        assertThrows(ProtocolError::class.java) { input.readMessage() }
    }
}
