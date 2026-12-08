package de.mrxmrq.remotecontrol.feature.pairing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import de.mrxmrq.remotecontrol.core.ui.RemoteControlTheme

enum class ConnectionStatus { Searching, Connecting, Connected }

/** Connection to a paired PC. Placeholder until the touchpad takes over the connected state. */
@Composable
fun ConnectionScreen(
    hostName: String,
    status: ConnectionStatus,
    onUnpair: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        when (status) {
            ConnectionStatus.Searching -> Progress(
                stringResource(R.string.connection_searching, hostName)
            )

            ConnectionStatus.Connecting -> Progress(
                stringResource(R.string.connection_connecting, hostName)
            )

            ConnectionStatus.Connected -> Text(
                text = stringResource(R.string.connection_connected, hostName),
                style = MaterialTheme.typography.headlineSmall
            )
        }
        OutlinedButton(onClick = onUnpair) { Text(stringResource(R.string.connection_unpair)) }
    }
}

@Preview(showBackground = true)
@Composable
private fun ConnectionScreenPreview() {
    RemoteControlTheme {
        ConnectionScreen("PC-MARVIN", ConnectionStatus.Connected, {})
    }
}
