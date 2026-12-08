package de.mrxmrq.remotecontrol.feature.discovery

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/** Android 17 made local network access a runtime permission. */
private const val LOCAL_NETWORK_PERMISSION_SDK = 37

internal class LocalNetworkPermission(val granted: Boolean, val request: () -> Unit)

/** Asks once on first composition; [LocalNetworkPermission.request] asks again. */
@Composable
internal fun rememberLocalNetworkPermission(): LocalNetworkPermission {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(context.hasLocalNetworkAccess()) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted = it }
    return remember(granted) {
        LocalNetworkPermission(granted) {
            launcher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
    }
}

private fun Context.hasLocalNetworkAccess(): Boolean =
    Build.VERSION.SDK_INT < LOCAL_NETWORK_PERMISSION_SDK ||
        checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) ==
        PackageManager.PERMISSION_GRANTED
