package de.mrxmrq.remotecontrol.core.network.discovery

import android.annotation.TargetApi
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import de.mrxmrq.remotecontrol.core.protocol.Protocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor
import kotlin.coroutines.resume

/**
 * [HostDiscovery] with Android's NsdManager (mDNS / DNS-SD).
 *
 * - Restarts when the default network changes, e.g. when the phone joins a Wi-Fi.
 * - Android 14+: watches each found service, so address changes arrive without a restart.
 * - Older versions resolve one service at a time, as NsdManager allows only one resolve there.
 * - Android 17+ needs the ACCESS_LOCAL_NETWORK runtime permission. Without it nothing is found.
 */
class NsdHostDiscovery(context: Context) : HostDiscovery {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    // All discovery state lives on this one thread, so it needs no locks.
    private val confined = Dispatchers.Default.limitedParallelism(1)

    @OptIn(ExperimentalCoroutinesApi::class)
    override val hosts: Flow<List<DiscoveredHost>> =
        defaultNetwork()
            .flatMapLatest { network -> if (network == null) flowOf(emptyList()) else discover() }
            .distinctUntilChanged()
            .flowOn(confined)

    private fun defaultNetwork(): Flow<Network?> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(network)
            }

            override fun onLost(network: Network) {
                trySend(null)
            }
        }
        connectivity.registerDefaultNetworkCallback(callback)
        awaitClose { connectivity.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()

    private fun discover(): Flow<List<DiscoveredHost>> = callbackFlow {
        val events = Channel<Event>(Channel.UNLIMITED)
        val found = mutableMapOf<String, DiscoveredHost>()
        val watchers = mutableMapOf<String, AutoCloseable>()

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                close(DiscoveryFailed(errorCode))
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

            override fun onServiceFound(info: NsdServiceInfo) {
                events.trySend(Event.Found(info))
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                events.trySend(Event.Lost(info.serviceName))
            }
        }

        launch {
            send(emptyList())
            for (event in events) {
                when (event) {
                    is Event.Found -> {
                        val name = event.info.serviceName
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            if (name !in watchers) watchers[name] = watch(event.info, events)
                            continue
                        }
                        val host = resolve(event.info)?.toHost() ?: continue
                        found[name] = host
                    }

                    is Event.Updated -> {
                        if (event.host != null) {
                            found[event.name] = event.host
                        } else {
                            found.remove(event.name)
                        }
                    }

                    is Event.Lost -> {
                        found.remove(event.name)
                        watchers.remove(event.name)?.close()
                    }
                }
                send(found.values.toHostList())
            }
        }

        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose {
            runCatching { nsd.stopServiceDiscovery(listener) }
            watchers.values.forEach(AutoCloseable::close)
            events.close()
        }
    }.retryWhen { cause, _ ->
        if (cause !is DiscoveryFailed) return@retryWhen false
        Log.w(TAG, "Discovery failed (${cause.errorCode}), retrying")
        delay(RETRY_DELAY_MS)
        true
    }

    @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun watch(info: NsdServiceInfo, events: Channel<Event>): AutoCloseable {
        val name = info.serviceName
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceUpdated(updated: NsdServiceInfo) {
                events.trySend(Event.Updated(name, updated.toHost()))
            }

            override fun onServiceLost() {
                events.trySend(Event.Updated(name, null))
            }

            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                Log.w(TAG, "Watching $name failed ($errorCode)")
            }

            override fun onServiceInfoCallbackUnregistered() = Unit
        }
        nsd.registerServiceInfoCallback(info, DIRECT, callback)
        return AutoCloseable { runCatching { nsd.unregisterServiceInfoCallback(callback) } }
    }

    /** Resolves on Android 13 and older. Retries while another resolve is still running. */
    @Suppress("DEPRECATION")
    private suspend fun resolve(info: NsdServiceInfo): NsdServiceInfo? {
        repeat(RESOLVE_ATTEMPTS) {
            val result = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
                suspendCancellableCoroutine<Resolve> { continuation ->
                    nsd.resolveService(
                        info,
                        object : NsdManager.ResolveListener {
                            override fun onServiceResolved(resolved: NsdServiceInfo) {
                                continuation.resume(Resolve.Done(resolved))
                            }

                            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                                continuation.resume(Resolve.Failed(errorCode))
                            }
                        }
                    )
                }
            }
            when (result) {
                is Resolve.Done -> return result.info
                is Resolve.Failed -> if (result.errorCode != NsdManager.FAILURE_ALREADY_ACTIVE) {
                    return null
                }
                null -> Unit
            }
            delay(RETRY_DELAY_MS / 4)
        }
        Log.w(TAG, "Resolving ${info.serviceName} failed")
        return null
    }

    @Suppress("DEPRECATION")
    private fun NsdServiceInfo.toHost(): DiscoveredHost? {
        val addresses = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            hostAddresses
        } else {
            listOfNotNull(host)
        }
        return parseHost(serviceName, port, addresses, attributes)
    }

    private sealed interface Event {
        class Found(val info: NsdServiceInfo) : Event

        /** [host] is null when the record is incomplete or gone for now. */
        class Updated(val name: String, val host: DiscoveredHost?) : Event

        class Lost(val name: String) : Event
    }

    private sealed interface Resolve {
        class Done(val info: NsdServiceInfo) : Resolve

        class Failed(val errorCode: Int) : Resolve
    }

    private class DiscoveryFailed(val errorCode: Int) : Exception("NSD error $errorCode")

    private companion object {
        const val TAG = "HostDiscovery"

        /** NsdManager wants the type without the domain. */
        val SERVICE_TYPE = Protocol.MDNS_SERVICE_TYPE.removeSuffix(".local.")

        const val RETRY_DELAY_MS = 2_000L
        const val RESOLVE_TIMEOUT_MS = 5_000L
        const val RESOLVE_ATTEMPTS = 3

        /** Callbacks only post events, so they can run on NsdManager's thread. */
        val DIRECT = Executor { it.run() }
    }
}
