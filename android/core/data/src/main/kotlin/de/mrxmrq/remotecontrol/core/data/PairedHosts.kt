package de.mrxmrq.remotecontrol.core.data

import android.content.Context

/** A PC this phone is paired with. */
data class PairedHost(
    /** Host `fp` as lowercase hex, the same value as the mDNS `id`. */
    val id: String,
    /** Computer name at pairing time. */
    val name: String,
    /** Where the last connection went. Lets the app connect before mDNS answers. */
    val lastEndpoint: Endpoint? = null
)

/** IP address literal and TCP port of a host. */
data class Endpoint(val address: String, val port: Int) {
    fun encode(): String = "$port $address"

    companion object {
        private val IP_LITERAL = Regex("[0-9a-fA-F.:]+(%[\\w.-]+)?")

        /** Reads a value from [encode]. Returns null for anything else. */
        fun decode(value: String): Endpoint? {
            val parts = value.split(' ', limit = 2)
            if (parts.size != 2) return null
            val port = parts[0].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            // Only IP literals, so turning one into an InetAddress never does a DNS lookup.
            return parts[1].takeIf(IP_LITERAL::matches)?.let { Endpoint(it, port) }
        }
    }
}

/** Paired hosts. Several hosts are allowed. */
interface PairedHostStore {
    fun all(): List<PairedHost>

    /** Adds a host or updates its name and endpoint. */
    fun put(host: PairedHost)

    fun remove(id: String)
}

/**
 * [PairedHostStore] in SharedPreferences, key is the host id.
 * Endpoints are in a file of their own, so entries from older versions stay valid.
 */
class SharedPreferencesPairedHostStore(context: Context) : PairedHostStore {
    private val names = context.getSharedPreferences("paired_hosts", Context.MODE_PRIVATE)
    private val endpoints =
        context.getSharedPreferences("paired_host_endpoints", Context.MODE_PRIVATE)

    override fun all(): List<PairedHost> = names.all
        .mapNotNull { (id, name) ->
            (name as? String)?.let {
                PairedHost(id, it, endpoints.getString(id, null)?.let(Endpoint::decode))
            }
        }
        .sortedBy { it.name.lowercase() }

    override fun put(host: PairedHost) {
        names.edit().putString(host.id, host.name).apply()
        val endpoint = host.lastEndpoint
        if (endpoint == null) {
            endpoints.edit().remove(host.id).apply()
        } else {
            endpoints.edit().putString(host.id, endpoint.encode()).apply()
        }
    }

    override fun remove(id: String) {
        names.edit().remove(id).apply()
        endpoints.edit().remove(id).apply()
    }
}
