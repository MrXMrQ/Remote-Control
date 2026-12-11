package de.mrxmrq.remotecontrol.core.network.input

import android.util.Log
import de.mrxmrq.remotecontrol.core.network.control.ControlConnection
import de.mrxmrq.remotecontrol.core.protocol.Message
import de.mrxmrq.remotecontrol.core.protocol.ProtocolError
import de.mrxmrq.remotecontrol.core.protocol.boolean
import de.mrxmrq.remotecontrol.core.protocol.bytes
import de.mrxmrq.remotecontrol.core.protocol.int
import de.mrxmrq.remotecontrol.core.protocol.jsonData
import de.mrxmrq.remotecontrol.core.protocol.long
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

enum class PointerButton(val wire: String) { Left("left"), Right("right"), Middle("middle") }

enum class ButtonAction(val wire: String) { Down("down"), Up("up"), Click("click") }

/** Pointer input for the connected PC. Called from the UI thread, never blocks. */
interface PointerInput {
    /** Moves the pointer and scrolls, in dp. [timeUs] is a monotonic clock in microseconds. */
    fun motion(dx: Float, dy: Float, scrollX: Float, scrollY: Float, timeUs: Long)

    /** Presses or releases a button after all motion sent so far. */
    fun button(button: PointerButton, action: ButtonAction)
}

/**
 * A session on a paired control connection, see docs/PROTOCOL.md (Session, Pointer, Keyboard).
 * Motion goes over encrypted UDP, buttons and keys over the control connection, in the order
 * called.
 */
class InputSession private constructor(
    private val connection: ControlConnection,
    private val sender: MotionSender
) : PointerInput,
    KeyboardInput {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outgoing = Channel<Message>(Channel.UNLIMITED)
    private val rekeying = AtomicBoolean(false)
    private val editable = MutableStateFlow(false)

    override val focusEditable: StateFlow<Boolean> = editable.asStateFlow()

    init {
        scope.launch {
            try {
                for (message in outgoing) connection.send(message.type, message.data)
            } catch (e: IOException) {
                // The connection closed; the session ends with it.
            }
        }
    }

    override fun motion(dx: Float, dy: Float, scrollX: Float, scrollY: Float, timeUs: Long) {
        sender.motion(dx, dy, scrollX, scrollY, timeUs)
        if (sender.needsRekey && rekeying.compareAndSet(false, true)) scope.launch { rekey() }
    }

    override fun button(button: PointerButton, action: ButtonAction) {
        val data = jsonData(
            "button" to button.wire,
            "action" to action.wire,
            "after" to sender.lastSeq
        )
        outgoing.trySend(Message("pointer.button", data))
    }

    override fun key(code: String, action: KeyAction) {
        outgoing.trySend(Message("keyboard.key", jsonData("code" to code, "action" to action.wire)))
    }

    override fun combo(codes: List<String>) {
        if (codes.isEmpty()) return
        val data = jsonData("codes" to JsonArray(codes.map(::JsonPrimitive)))
        outgoing.trySend(Message("keyboard.combo", data))
    }

    override fun text(text: String) {
        for (chunk in text.chunkedByCodePoints(KeyboardInput.MAX_TEXT)) {
            outgoing.trySend(Message("keyboard.text", jsonData("text" to chunk)))
        }
    }

    override fun watchFocus(on: Boolean) {
        if (!on) editable.value = false
        outgoing.trySend(Message("keyboard.watch", jsonData("focus" to on)))
    }

    /** Takes a message from the host that is not a reply, e.g. `keyboard.focus`. */
    fun receive(message: Message) {
        when (message.type) {
            "keyboard.focus" -> editable.value = message.data.boolean("editable") == true
        }
    }

    fun close() {
        outgoing.close()
        scope.cancel()
        sender.close()
    }

    private suspend fun rekey() {
        try {
            val started = connection.request("session.rekey").toStarted()
            sender.rekey(started.sessionId, started.key)
        } catch (e: ProtocolError) {
            Log.w(TAG, "Rekey failed", e)
        } catch (e: IOException) {
            // The connection closed.
        } finally {
            rekeying.set(false)
        }
    }

    companion object {
        private const val TAG = "InputSession"

        /** DSCP "expedited forwarding": Wi-Fi sends these packets in the low latency queue. */
        private const val TRAFFIC_CLASS_EF = 0xB8

        /**
         * Starts a session on a paired [connection]. Throws [ProtocolError] if the host refused,
         * [IOException] if the connection closed.
         */
        suspend fun start(connection: ControlConnection): InputSession {
            val started = connection.request("session.start").toStarted()
            val socket = withContext(Dispatchers.IO) {
                DatagramSocket().apply {
                    runCatching { trafficClass = TRAFFIC_CLASS_EF }
                    connect(InetSocketAddress(connection.hostAddress, started.udpPort))
                }
            }
            return InputSession(connection, MotionSender(socket, started.sessionId, started.key))
        }

        private class Started(val sessionId: Int, val key: ByteArray, val udpPort: Int)

        private fun Message.toStarted(): Started {
            val id = data.long("session_id")?.takeIf { it in 1..0xFFFF_FFFFL }
            val key = data.bytes("key", MotionPacket.KEY_SIZE)
            val port = data.int("udp_port")?.takeIf { it in 1..0xFFFF }
            if (type != "session.started" || id == null || key == null || port == null) {
                throw ProtocolError("invalid_message", "malformed session.started")
            }
            return Started(id.toInt(), key, port)
        }
    }
}
