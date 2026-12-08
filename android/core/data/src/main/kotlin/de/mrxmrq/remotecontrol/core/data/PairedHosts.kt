package de.mrxmrq.remotecontrol.core.data

import android.content.Context

/** A PC this phone is paired with. */
data class PairedHost(
    /** Host `fp` as lowercase hex, the same value as the mDNS `id`. */
    val id: String,
    /** Computer name at pairing time. */
    val name: String
)

/** Paired hosts. Several hosts are allowed. */
interface PairedHostStore {
    fun all(): List<PairedHost>

    /** Adds or renames a host. */
    fun put(host: PairedHost)

    fun remove(id: String)
}

/** [PairedHostStore] in SharedPreferences: one entry per host, key is the id, value the name. */
class SharedPreferencesPairedHostStore(context: Context) : PairedHostStore {
    private val prefs = context.getSharedPreferences("paired_hosts", Context.MODE_PRIVATE)

    override fun all(): List<PairedHost> = prefs.all
        .mapNotNull { (id, name) -> (name as? String)?.let { PairedHost(id, it) } }
        .sortedBy { it.name.lowercase() }

    override fun put(host: PairedHost) {
        prefs.edit().putString(host.id, host.name).apply()
    }

    override fun remove(id: String) {
        prefs.edit().remove(id).apply()
    }
}
