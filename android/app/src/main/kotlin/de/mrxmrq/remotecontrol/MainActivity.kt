package de.mrxmrq.remotecontrol

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.mrxmrq.remotecontrol.core.network.connection.ConnectionState
import de.mrxmrq.remotecontrol.core.ui.RemoteControlTheme
import de.mrxmrq.remotecontrol.feature.discovery.DiscoveryRoute
import de.mrxmrq.remotecontrol.feature.pairing.ConnectionScreen
import de.mrxmrq.remotecontrol.feature.pairing.ConnectionStatus
import de.mrxmrq.remotecontrol.feature.pairing.PairingScreen
import de.mrxmrq.remotecontrol.feature.touchpad.TouchpadScreen

class MainActivity : ComponentActivity() {
    private val app get() = application as RemoteControlApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RemoteControlTheme {
                Scaffold { padding ->
                    AppContent(app, Modifier.padding(padding))
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        app.connector.start()
    }

    override fun onStop() {
        super.onStop()
        // Until the connection runs in the background (#39), it only lives while the app is visible.
        app.connector.stop()
    }
}

@Composable
private fun AppContent(app: RemoteControlApp, modifier: Modifier = Modifier) {
    val connector = app.connector
    val state by connector.state.collectAsStateWithLifecycle()
    when (val current = state) {
        ConnectionState.Idle -> DiscoveryRoute(
            discovery = app.discovery,
            onHostSelected = connector::pair,
            modifier = modifier
        )

        is ConnectionState.Pairing -> PairingScreen(
            hostName = current.hostName,
            step = current.step,
            onSubmitCode = connector::submitCode,
            onReject = connector::rejectCode,
            onBack = connector::dismiss,
            modifier = modifier
        )

        // After a drop the touchpad stays, so a short reconnect does not swap the screen.
        is ConnectionState.Searching -> if (current.reconnecting) {
            TouchpadScreen(current.hostName, null, connector::unpair, modifier)
        } else {
            ConnectionScreen(
                current.hostName,
                ConnectionStatus.Searching,
                connector::unpair,
                modifier
            )
        }

        is ConnectionState.Connecting -> if (current.reconnecting) {
            TouchpadScreen(current.hostName, null, connector::unpair, modifier)
        } else {
            ConnectionScreen(
                current.hostName,
                ConnectionStatus.Connecting,
                connector::unpair,
                modifier
            )
        }

        is ConnectionState.Connected -> TouchpadScreen(
            hostName = current.host.name,
            pointer = current.pointer,
            onUnpair = connector::unpair,
            modifier = modifier
        )
    }
}
