package de.mrxmrq.remotecontrol

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.ui.Modifier
import de.mrxmrq.remotecontrol.core.network.discovery.DiscoveredHost
import de.mrxmrq.remotecontrol.core.network.discovery.NsdHostDiscovery
import de.mrxmrq.remotecontrol.core.ui.RemoteControlTheme
import de.mrxmrq.remotecontrol.feature.discovery.DiscoveryRoute

class MainActivity : ComponentActivity() {
    private val discovery by lazy { NsdHostDiscovery(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RemoteControlTheme {
                Scaffold { padding ->
                    DiscoveryRoute(
                        discovery = discovery,
                        onHostSelected = ::onHostSelected,
                        modifier = Modifier.padding(padding)
                    )
                }
            }
        }
    }

    // Pairing replaces this.
    private fun onHostSelected(host: DiscoveredHost) {
        val address = host.addresses.first().hostAddress
        Toast.makeText(this, "${host.name} · $address:${host.tcpPort}", Toast.LENGTH_SHORT).show()
    }
}
