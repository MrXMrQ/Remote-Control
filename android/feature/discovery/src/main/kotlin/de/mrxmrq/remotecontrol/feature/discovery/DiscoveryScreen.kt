package de.mrxmrq.remotecontrol.feature.discovery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.mrxmrq.remotecontrol.core.network.discovery.DiscoveredHost
import de.mrxmrq.remotecontrol.core.network.discovery.HostDiscovery
import de.mrxmrq.remotecontrol.core.ui.RemoteControlTheme
import kotlinx.coroutines.delay
import java.net.InetAddress

/** After this long without a result the screen shows a hint. */
private const val HINT_DELAY_MS = 8_000L

/**
 * Lists PCs in the local network. Searches only while the screen is visible.
 */
@Composable
fun DiscoveryRoute(
    discovery: HostDiscovery,
    onHostSelected: (DiscoveredHost) -> Unit,
    modifier: Modifier = Modifier
) {
    val permission = rememberLocalNetworkPermission()
    LaunchedEffect(Unit) { if (!permission.granted) permission.request() }

    if (!permission.granted) {
        PermissionNeeded(onGrant = permission.request, modifier = modifier)
        return
    }
    val hosts by remember(discovery) { discovery.hosts }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    DiscoveryScreen(hosts = hosts, onHostSelected = onHostSelected, modifier = modifier)
}

@Composable
fun DiscoveryScreen(
    hosts: List<DiscoveredHost>,
    onHostSelected: (DiscoveredHost) -> Unit,
    modifier: Modifier = Modifier
) {
    var showHint by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(HINT_DELAY_MS)
        showHint = true
    }

    Column(modifier = modifier.fillMaxSize().padding(16.dp)) {
        Text(
            text = stringResource(R.string.discovery_title),
            style = MaterialTheme.typography.headlineMedium
        )
        Row(
            modifier = Modifier.padding(vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(stringResource(R.string.discovery_searching))
        }
        if (hosts.isEmpty() && showHint) {
            Text(
                text = stringResource(R.string.discovery_nothing_found),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        LazyColumn(modifier = Modifier.fillMaxWidth()) {
            items(hosts, key = { it.id }) { host ->
                HostItem(host = host, onClick = { onHostSelected(host) })
            }
        }
    }
}

@Composable
private fun HostItem(host: DiscoveredHost, onClick: () -> Unit) {
    val details = if (host.isCompatible) {
        host.addresses.first().hostAddress.orEmpty()
    } else {
        stringResource(R.string.discovery_incompatible)
    }
    ListItem(
        headlineContent = { Text(host.name) },
        supportingContent = { Text(details) },
        modifier = Modifier.clickable(enabled = host.isCompatible, onClick = onClick)
    )
}

@Composable
private fun PermissionNeeded(onGrant: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(stringResource(R.string.discovery_permission))
        Button(onClick = onGrant) { Text(stringResource(R.string.discovery_permission_grant)) }
    }
}

@Preview(showBackground = true)
@Composable
private fun DiscoveryScreenPreview() {
    val host = DiscoveredHost(
        id = "ab".repeat(32),
        name = "PC-MARVIN",
        addresses = listOf(InetAddress.getByName("192.168.1.20")),
        tcpPort = 47820,
        udpPort = 47820,
        protocolVersion = 1
    )
    RemoteControlTheme {
        DiscoveryScreen(hosts = listOf(host), onHostSelected = {})
    }
}
