package de.mrxmrq.remotecontrol.core.network.connection

import android.util.Log
import de.mrxmrq.remotecontrol.core.crypto.DeviceIdentity
import de.mrxmrq.remotecontrol.core.crypto.hexToBytes
import de.mrxmrq.remotecontrol.core.data.Endpoint
import de.mrxmrq.remotecontrol.core.data.PairedHost
import de.mrxmrq.remotecontrol.core.data.PairedHostStore
import de.mrxmrq.remotecontrol.core.network.connectivity.NetworkMonitor
import de.mrxmrq.remotecontrol.core.network.control.CertificateRejectedException
import de.mrxmrq.remotecontrol.core.network.control.ConnectionClosedException
import de.mrxmrq.remotecontrol.core.network.control.ControlConnection
import de.mrxmrq.remotecontrol.core.network.control.DeviceInfo
import de.mrxmrq.remotecontrol.core.network.discovery.DiscoveredHost
import de.mrxmrq.remotecontrol.core.network.discovery.HostDiscovery
import de.mrxmrq.remotecontrol.core.network.input.InputSession
import de.mrxmrq.remotecontrol.core.network.input.KeyboardInput
import de.mrxmrq.remotecontrol.core.network.input.PointerInput
import de.mrxmrq.remotecontrol.core.network.pairing.PairingClient
import de.mrxmrq.remotecontrol.core.network.pairing.PairingError
import de.mrxmrq.remotecontrol.core.network.pairing.PairingState
import de.mrxmrq.remotecontrol.core.protocol.ProtocolError
import java.io.IOException
import java.net.Inet4Address
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface ConnectionState {
    /** No paired host: the user picks a PC to pair with. */
    data object Idle : ConnectionState

    /**
     * Waiting for a paired host to show up in the network.
     * [reconnecting]: the connection to it just dropped.
     */
    data class Searching(val hostName: String, val reconnecting: Boolean = false) :
        ConnectionState

    data class Connecting(val hostName: String, val reconnecting: Boolean = false) :
        ConnectionState

    data class Pairing(val hostName: String, val step: PairingState) : ConnectionState

    /** [keyboard] is null if the host or the app lacks the keyboard module. */
    data class Connected(
        val host: PairedHost,
        val connection: ControlConnection,
        val pointer: PointerInput,
        val keyboard: KeyboardInput?
    ) : ConnectionState
}

/**
 * Keeps the app connected to a paired host: pair once, then connect automatically
 * whenever a paired host shows up in the network, and again when the connection drops.
 *
 * All functions must be called on [scope]'s thread (the main thread in the app).
 */
class HostConnector(
    private val discovery: HostDiscovery,
    private val pairedHosts: PairedHostStore,
    private val identity: () -> DeviceIdentity,
    private val device: DeviceInfo,
    private val networkMonitor: NetworkMonitor,
    private val scope: CoroutineScope
) {
    private val mutableState = MutableStateFlow(initialState())
    val state: StateFlow<ConnectionState> = mutableState.asStateFlow()

    private var job: Job? = null
    private var pairing: PairingClient? = null

    /** Starts connecting to paired hosts. Called when the app becomes visible. */
    fun start() {
        if (job?.isActive != true) switchTo { autoConnect() }
    }

    /** Disconnects. Called when the app is no longer visible. A running pairing continues. */
    fun stop() {
        if (state.value is ConnectionState.Pairing) return
        switchTo(null)
        mutableState.value = initialState()
    }

    /** Pairs with [host], then stays connected to it. */
    fun pair(host: DiscoveredHost) = switchTo {
        mutableState.value = ConnectionState.Pairing(host.name, PairingState.Starting)
        val connection = try {
            ControlConnection.open(host.addresses, host.tcpPort, host.id.hexToBytes(), null, device)
        } catch (e: IOException) {
            Log.w(TAG, "Connecting to ${host.name} failed", e)
            mutableState.value =
                ConnectionState.Pairing(host.name, PairingState.Failed(PairingError.ConnectionLost))
            return@switchTo
        } catch (e: ProtocolError) {
            Log.w(TAG, "${host.name} refused the connection", e)
            mutableState.value =
                ConnectionState.Pairing(host.name, PairingState.Failed(PairingError.Failed))
            return@switchTo
        }
        var paired: PairedHost? = null
        try {
            val identity = try {
                loadIdentity()
            } catch (e: IdentityException) {
                Log.w(TAG, "No device identity", e.cause)
                mutableState.value =
                    ConnectionState.Pairing(host.name, PairingState.Failed(PairingError.Failed))
                return@switchTo
            }
            val client = PairingClient(connection, identity, device.name)
            pairing = client
            val mirror = launch {
                client.state.collect { mutableState.value = ConnectionState.Pairing(host.name, it) }
            }
            val result = client.run()
            mirror.cancel()
            mutableState.value = ConnectionState.Pairing(host.name, result)
            if (result !is PairingState.Done) return@switchTo
            val pinned = PairedHost(
                host.id,
                connection.welcome.hostName.ifBlank { host.name },
                connection.endpoint()
            )
            pairedHosts.put(pinned)
            paired = pinned
            stayConnected(pinned, connection)
        } finally {
            pairing = null
            connection.close()
        }
        if (paired != null) autoConnect(dropped = paired)
    }

    /** The user typed the code shown on the PC. */
    fun submitCode(code: String) {
        pairing?.submitCode(code)
    }

    /** Cancels a pairing that has not finished. */
    fun rejectCode() {
        val client = pairing ?: return dismiss()
        scope.launch {
            client.reject()
            delay(CANCEL_GRACE_MS)
            dismiss()
        }
    }

    /** Leaves a failed or cancelled pairing and goes back to the start. */
    fun dismiss() = switchTo { autoConnect() }

    /**
     * Removes the pairing. When connected, the host removes it too; otherwise only this phone
     * forgets its paired hosts and the PC keeps an unused entry until it is removed there.
     */
    fun unpair() {
        val connected = state.value as? ConnectionState.Connected
        switchTo {
            if (connected != null) {
                runCatching { connected.connection.send("pair.remove") }
                connected.connection.close()
                pairedHosts.remove(connected.host.id)
            } else {
                pairedHosts.all().forEach { pairedHosts.remove(it.id) }
            }
            autoConnect()
        }
    }

    /** Connects to paired hosts until none is left. [dropped]: its connection just ended. */
    private suspend fun autoConnect(dropped: PairedHost? = null) {
        // The host whose connection just dropped, so the app shows it as reconnecting.
        var lost = dropped
        while (true) {
            val paired = pairedHosts.all()
            if (paired.isEmpty()) {
                mutableState.value = ConnectionState.Idle
                return
            }
            val (pin, connection) = when (val attempt = connectToPaired(paired, lost)) {
                is Attempt.Connected -> attempt

                is Attempt.Rejected -> {
                    Log.i(TAG, "${attempt.host.name} does not know this phone anymore")
                    pairedHosts.remove(attempt.host.id)
                    lost = null
                    continue
                }
            }
            try {
                if (!connection.welcome.paired) {
                    Log.i(TAG, "${pin.name} removed the pairing")
                    pairedHosts.remove(pin.id)
                    lost = null
                    continue
                }
                val current = pin.copy(
                    name = connection.welcome.hostName.ifBlank { pin.name },
                    lastEndpoint = connection.endpoint()
                )
                if (current != pin) pairedHosts.put(current)
                val closed = stayConnected(current, connection)
                lost = current
                if (closed.byeReason == "revoked") {
                    pairedHosts.remove(pin.id)
                    lost = null
                }
            } finally {
                connection.close()
            }
        }
    }

    private sealed interface Attempt {
        data class Connected(val host: PairedHost, val connection: ControlConnection) : Attempt

        /** The host refused this phone twice in a row: it removed the pairing. */
        data class Rejected(val host: PairedHost) : Attempt
    }

    /**
     * Connects to one of the [paired] hosts. Tries the address of the last connection at once,
     * then what mDNS reports. Retries with [Backoff]; a network change or a new mDNS answer
     * retries at once. Discovery runs only while searching, not while connected.
     */
    private suspend fun connectToPaired(paired: List<PairedHost>, lost: PairedHost?): Attempt =
        coroutineScope {
            val search = Search(paired, lost)
            val watch = launch {
                launch {
                    discovery.hosts.collect {
                        search.found = it
                        search.changes.value++
                    }
                }
                launch { networkMonitor.network.collect { search.changes.value++ } }
            }
            try {
                search.run()
            } finally {
                watch.cancel()
            }
        }

    private inner class Search(private val paired: List<PairedHost>, lost: PairedHost?) {
        var found = emptyList<DiscoveredHost>()

        /** Counts mDNS and network changes. */
        val changes = MutableStateFlow(0)

        private val reconnecting = lost != null
        private val shownName = (lost ?: paired.first()).name
        private val backoff = Backoff()
        private val rejections = mutableMapOf<String, Int>()

        suspend fun run(): Attempt {
            while (true) {
                val seen = changes.value
                val targets = targets(paired, found)
                for (target in targets) {
                    mutableState.value = ConnectionState.Connecting(target.host.name, reconnecting)
                    try {
                        return Attempt.Connected(target.host, open(target))
                    } catch (e: CertificateRejectedException) {
                        // Twice in a row, so a network hiccup at the wrong moment does not
                        // remove the pairing.
                        val count = (rejections[target.host.id] ?: 0) + 1
                        rejections[target.host.id] = count
                        if (count >= 2) return Attempt.Rejected(target.host)
                    } catch (e: IOException) {
                        Log.w(TAG, "Connecting to ${target.host.name} failed: $e")
                    } catch (e: ProtocolError) {
                        Log.w(TAG, "${target.host.name} refused the connection", e)
                    } catch (e: IdentityException) {
                        Log.w(TAG, "No device identity", e.cause)
                    }
                }
                mutableState.value = ConnectionState.Searching(shownName, reconnecting)
                if (targets.isEmpty()) {
                    // Nothing to try until mDNS or the network reports something.
                    changes.first { it != seen }
                    backoff.reset()
                    continue
                }
                val changed = withTimeoutOrNull(backoff.next()) { changes.first { it != seen } }
                if (changed != null) backoff.reset()
            }
        }
    }

    /** A module is active when both sides list it, see docs/PROTOCOL.md (Core). */
    private fun ControlConnection.isActive(module: String) =
        module in device.modules && module in welcome.modules

    private fun ControlConnection.endpoint() =
        hostAddress.hostAddress?.let { Endpoint(it, hostPort) }

    private suspend fun open(target: Target): ControlConnection = ControlConnection.open(
        target.addresses,
        target.port,
        target.host.id.hexToBytes(),
        loadIdentity(),
        device,
        if (target.remembered) REMEMBERED_TIMEOUT_MS else ControlConnection.CONNECT_TIMEOUT_MS
    )

    /** Starts the input session and shows the connection as connected until it closes. */
    private suspend fun stayConnected(
        host: PairedHost,
        connection: ControlConnection
    ): ConnectionClosedException {
        val input = try {
            InputSession.start(connection)
        } catch (e: ProtocolError) {
            Log.w(TAG, "${host.name} refused the session", e)
            delay(RETRY_DELAY_MS)
            return ConnectionClosedException(cause = e)
        } catch (e: IOException) {
            Log.w(TAG, "Starting the session with ${host.name} failed", e)
            return ConnectionClosedException(cause = e)
        }
        return coroutineScope {
            val watch = launch { closeOnNetworkChange(connection) }
            try {
                val keyboard = input.takeIf { connection.isActive(KeyboardInput.MODULE) }
                mutableState.value = ConnectionState.Connected(host, connection, input, keyboard)
                try {
                    for (message in connection.incoming) input.receive(message)
                } catch (e: ConnectionClosedException) {
                    return@coroutineScope e
                }
                connection.awaitClosed()
            } finally {
                watch.cancel()
                input.close()
            }
        }
    }

    /**
     * Closes [connection] when the phone leaves the network it runs in, e.g. switches Wi-Fi.
     * Without this the dead connection would only be noticed after the receive timeout.
     * Only counts once the phone's address showed up in the default network: if the default is
     * mobile data while the PC is reached over Wi-Fi, changes there do not matter.
     */
    private suspend fun closeOnNetworkChange(connection: ControlConnection) {
        val local = connection.localAddress as? Inet4Address ?: return
        var inside = false
        networkMonitor.network.first { network ->
            val now = network != null && local in network.addresses
            (inside && !now).also { inside = now }
        }
        Log.i(TAG, "Network changed, reconnecting")
        connection.close()
    }

    /** Loads or creates the Keystore key. Throws [IdentityException] if the Keystore fails. */
    private suspend fun loadIdentity(): DeviceIdentity = withContext(Dispatchers.IO) {
        try {
            identity()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IdentityException(e)
        }
    }

    private class IdentityException(cause: Exception) : Exception(cause)

    private fun switchTo(block: (suspend CoroutineScope.() -> Unit)?) {
        val previous = job
        job = block?.let {
            scope.launch {
                previous?.cancelAndJoin()
                it()
            }
        }
        if (block == null) previous?.cancel()
    }

    private fun initialState(): ConnectionState =
        pairedHosts.all().firstOrNull()?.let { ConnectionState.Searching(it.name) }
            ?: ConnectionState.Idle

    private companion object {
        const val TAG = "HostConnector"
        const val RETRY_DELAY_MS = 2_000L

        /** An address from the last connection may be gone; mDNS takes over then. */
        const val REMEMBERED_TIMEOUT_MS = 1_500

        /** Time for pair.cancel to reach the host before the connection closes. */
        const val CANCEL_GRACE_MS = 300L
    }
}
