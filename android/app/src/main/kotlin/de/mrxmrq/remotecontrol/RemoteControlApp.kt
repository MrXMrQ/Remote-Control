package de.mrxmrq.remotecontrol

import android.app.Application
import android.os.Build
import android.provider.Settings
import de.mrxmrq.remotecontrol.core.crypto.KeystoreIdentity
import de.mrxmrq.remotecontrol.core.data.SharedPreferencesPairedHostStore
import de.mrxmrq.remotecontrol.core.network.connection.HostConnector
import de.mrxmrq.remotecontrol.core.network.connectivity.AndroidNetworkMonitor
import de.mrxmrq.remotecontrol.core.network.control.DeviceInfo
import de.mrxmrq.remotecontrol.core.network.discovery.NsdHostDiscovery
import de.mrxmrq.remotecontrol.core.network.input.KeyboardInput
import kotlinx.coroutines.MainScope

/** Holds the objects that live as long as the app process. */
class RemoteControlApp : Application() {
    private val networkMonitor by lazy { AndroidNetworkMonitor(this) }

    val discovery by lazy { NsdHostDiscovery(this, networkMonitor) }

    val connector by lazy {
        HostConnector(
            discovery = discovery,
            pairedHosts = SharedPreferencesPairedHostStore(this),
            identity = KeystoreIdentity::loadOrCreate,
            device = DeviceInfo(
                name = deviceName(),
                appVersion = appVersion(),
                modules = mapOf(KeyboardInput.MODULE to KeyboardInput.VERSION)
            ),
            networkMonitor = networkMonitor,
            scope = MainScope()
        )
    }

    /** The name the user gave the phone, e.g. "Marvins Pixel". */
    private fun deviceName(): String =
        Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME)?.takeIf {
            it.isNotBlank()
        }
            ?: Build.MODEL

    @Suppress("DEPRECATION")
    private fun appVersion(): String =
        packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
}
