package de.mrxmrq.remotecontrol.core.network.control

import de.mrxmrq.remotecontrol.core.crypto.DeviceIdentity
import de.mrxmrq.remotecontrol.core.crypto.fingerprint
import de.mrxmrq.remotecontrol.core.protocol.Message
import de.mrxmrq.remotecontrol.core.protocol.Protocol
import de.mrxmrq.remotecontrol.core.protocol.ProtocolError
import de.mrxmrq.remotecontrol.core.protocol.boolean
import de.mrxmrq.remotecontrol.core.protocol.int
import de.mrxmrq.remotecontrol.core.protocol.jsonData
import de.mrxmrq.remotecontrol.core.protocol.readMessage
import de.mrxmrq.remotecontrol.core.protocol.string
import de.mrxmrq.remotecontrol.core.protocol.writeMessage
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Sent in `core.hello`. */
data class DeviceInfo(
    val name: String,
    val appVersion: String,
    val modules: Map<String, Int> = emptyMap()
)

/** Content of `core.welcome`. */
data class Welcome(
    val paired: Boolean,
    val hostName: String,
    val hostVersion: String,
    val modules: Map<String, Int>
)

/** The connection closed. [byeReason] is set if the host said `core.bye` before. */
class ConnectionClosedException(val byeReason: String? = null, cause: Throwable? = null) :
    IOException(byeReason?.let { "Host closed the connection: $it" } ?: "Connection closed", cause)

/**
 * The host is the expected one, but closed the connection right after the app presented its
 * certificate: most likely the host does not know this app anymore.
 */
class CertificateRejectedException(cause: Throwable) :
    IOException("Host rejected the app certificate", cause)

/**
 * Control connection to a host: TLS, hello and welcome, keepalive, requests and replies.
 * See docs/PROTOCOL.md (TLS, Core).
 *
 * Messages that are not replies to [request] and not `core.*` arrive in [incoming], in order.
 * [incoming] has one reader at a time.
 */
class ControlConnection private constructor(
    private val socket: SSLSocket,
    private val input: DataInputStream,
    private val output: OutputStream,
    val welcome: Welcome
) {
    /** `fp` of the certificate the host presented in the handshake. */
    val hostFp: ByteArray = fingerprint(socket.session.peerCertificates.first().encoded)

    /** Address the connection goes to; UDP motion goes to the same host. */
    val hostAddress: InetAddress = socket.inetAddress

    val hostPort: Int = socket.port

    /** The phone's own address in this connection. */
    val localAddress: InetAddress = socket.localAddress

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nextId = AtomicInteger(HELLO_ID + 1)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<Message>>()
    private val closing = AtomicBoolean(false)
    private val closed = CompletableDeferred<ConnectionClosedException>()
    private val messages = Channel<Message>(Channel.UNLIMITED)

    @Volatile
    private var lastSent = System.nanoTime()

    val incoming: ReceiveChannel<Message> get() = messages

    private fun start() {
        scope.launch { readLoop() }
        scope.launch { keepalive() }
    }

    suspend fun send(type: String, data: JsonObject = Message.EMPTY) = withContext(Dispatchers.IO) {
        write(Message(type, data))
    }

    /** Sends a request and waits for its reply. A `core.error` reply throws [ProtocolError]. */
    suspend fun request(type: String, data: JsonObject = Message.EMPTY): Message {
        val id = nextId.getAndIncrement()
        val reply = CompletableDeferred<Message>()
        pending[id] = reply
        try {
            if (closing.get()) throw closed.await()
            withContext(Dispatchers.IO) { write(Message(type, data, id = id)) }
            val message = reply.await()
            if (message.type == "core.error") throw message.toError()
            return message
        } finally {
            pending.remove(id)
        }
    }

    /** Waits until the connection is closed. */
    suspend fun awaitClosed(): ConnectionClosedException = closed.await()

    suspend fun close() {
        withContext(NonCancellable + Dispatchers.IO) { shutdown(ConnectionClosedException()) }
    }

    private fun write(message: Message) {
        synchronized(output) {
            output.writeMessage(message)
            output.flush()
            lastSent = System.nanoTime()
        }
    }

    private fun readLoop() {
        var reason = ConnectionClosedException()
        try {
            while (true) {
                val message = input.readMessage()
                when (message.type) {
                    "core.ping" -> write(Message("core.pong"))

                    "core.pong" -> Unit

                    "core.bye" -> {
                        reason = ConnectionClosedException(message.data.string("reason"))
                        break
                    }

                    else -> {
                        val waiting = message.re?.let(pending::remove)
                        if (waiting ==
                            null
                        ) {
                            messages.trySend(message)
                        } else {
                            waiting.complete(message)
                        }
                    }
                }
            }
        } catch (e: IOException) {
            reason = ConnectionClosedException(cause = e)
        } catch (e: ProtocolError) {
            reason = ConnectionClosedException(cause = e)
        } finally {
            shutdown(reason)
        }
    }

    private suspend fun keepalive() {
        while (scope.isActive) {
            val idleMs = (System.nanoTime() - lastSent) / 1_000_000
            if (idleMs >= Protocol.PING_AFTER_MS) {
                try {
                    write(Message("core.ping"))
                } catch (e: IOException) {
                    shutdown(ConnectionClosedException(cause = e))
                    return
                }
                delay(Protocol.PING_AFTER_MS.toLong())
            } else {
                delay(Protocol.PING_AFTER_MS - idleMs)
            }
        }
    }

    private fun shutdown(reason: ConnectionClosedException) {
        if (!closing.compareAndSet(false, true)) return
        runCatching { socket.close() }
        messages.close(reason)
        pending.values.forEach { it.completeExceptionally(reason) }
        closed.complete(reason)
        scope.cancel()
    }

    companion object {
        private const val HELLO_ID = 1
        const val CONNECT_TIMEOUT_MS = 3_000

        /**
         * Connects to the first reachable address and exchanges hello and welcome.
         * [connectTimeoutMs] applies to each address.
         * Only a host with the certificate fingerprint [hostFp] is accepted.
         * With [identity] the app presents its certificate, which a paired host knows.
         *
         * Throws [ProtocolError] if the host refused the hello (e.g. `version_unsupported`),
         * [CertificateRejectedException] if the host refused [identity], otherwise [IOException].
         */
        suspend fun open(
            addresses: List<InetAddress>,
            port: Int,
            hostFp: ByteArray,
            identity: DeviceIdentity?,
            device: DeviceInfo,
            connectTimeoutMs: Int = CONNECT_TIMEOUT_MS
        ): ControlConnection {
            // Not cancellable while connecting (bounded by timeouts), so an open connection is never lost.
            val connection = withContext(NonCancellable + Dispatchers.IO) {
                var failure: IOException = IOException("No address to connect to")
                for (address in addresses) {
                    try {
                        return@withContext connect(
                            InetSocketAddress(address, port),
                            hostFp,
                            identity,
                            device,
                            connectTimeoutMs
                        )
                    } catch (e: CertificateRejectedException) {
                        throw e
                    } catch (e: IOException) {
                        failure = e
                    }
                }
                throw failure
            }
            try {
                currentCoroutineContext().ensureActive()
            } catch (e: CancellationException) {
                connection.close()
                throw e
            }
            return connection
        }

        private fun connect(
            address: InetSocketAddress,
            hostFp: ByteArray,
            identity: DeviceIdentity?,
            device: DeviceInfo,
            connectTimeoutMs: Int
        ): ControlConnection {
            val tls = PinnedTls(hostFp, identity)
            val raw = Socket()
            try {
                raw.tcpNoDelay = true
                raw.connect(address, connectTimeoutMs)
                raw.soTimeout = Protocol.RECEIVE_TIMEOUT_MS
                val socket = tls.socketFactory.createSocket(
                    raw,
                    address.hostString,
                    address.port,
                    true
                ) as SSLSocket
                socket.enabledProtocols = arrayOf("TLSv1.3")
                val input = DataInputStream(BufferedInputStream(socket.inputStream))
                val output = BufferedOutputStream(socket.outputStream)
                try {
                    socket.startHandshake()
                    output.writeMessage(hello(device))
                    output.flush()
                    val welcome = input.readMessage()
                    if (welcome.type == "core.error") throw welcome.toError()
                    if (welcome.type !=
                        "core.welcome"
                    ) {
                        throw ProtocolError("invalid_message", "expected core.welcome")
                    }
                    return ControlConnection(socket, input, output, welcome.toWelcome()).also {
                        it.start()
                    }
                } catch (e: IOException) {
                    // In TLS 1.3 the host checks the app certificate after the handshake, so a refusal
                    // shows up as an alert or a closed connection before core.welcome.
                    val refused = e is SSLException || e is EOFException || e is SocketException
                    if (identity != null && tls.hostVerified &&
                        refused
                    ) {
                        throw CertificateRejectedException(e)
                    }
                    throw e
                }
            } catch (e: Throwable) {
                runCatching { raw.close() }
                throw e
            }
        }

        private fun hello(device: DeviceInfo) = Message(
            "core.hello",
            jsonData(
                "protocol" to Protocol.VERSION,
                "channel" to "control",
                "device" to jsonData(
                    "name" to device.name,
                    "platform" to "android",
                    "app_version" to device.appVersion
                ),
                "modules" to JsonObject(device.modules.mapValues { JsonPrimitive(it.value) })
            ),
            id = HELLO_ID
        )

        private fun Message.toWelcome(): Welcome {
            val host = data["host"] as? JsonObject ?: Message.EMPTY
            val modules = data["modules"] as? JsonObject ?: Message.EMPTY
            return Welcome(
                paired = data.boolean("paired") == true,
                hostName = host.string("name").orEmpty(),
                hostVersion = host.string("host_version").orEmpty(),
                modules = modules.keys.mapNotNull { key ->
                    modules.int(key)?.let { key to it }
                }.toMap()
            )
        }

        private fun Message.toError() = ProtocolError(
            data.string("code") ?: "internal",
            data.string("message").orEmpty()
        )
    }
}
