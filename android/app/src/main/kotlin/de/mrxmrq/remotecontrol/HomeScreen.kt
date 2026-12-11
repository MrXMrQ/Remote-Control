package de.mrxmrq.remotecontrol

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.mrxmrq.remotecontrol.core.network.input.KeyboardInput
import de.mrxmrq.remotecontrol.core.network.input.PointerInput
import de.mrxmrq.remotecontrol.feature.keyboard.KeyboardButton
import de.mrxmrq.remotecontrol.feature.keyboard.KeyboardPanel
import de.mrxmrq.remotecontrol.feature.keyboard.rememberKeyboardState
import de.mrxmrq.remotecontrol.feature.touchpad.TouchpadScreen

/** Input for the features. Without input the connection is being restored. */
class Controls(
    val hostName: String,
    val pointer: PointerInput?,
    val keyboard: KeyboardInput?,
    /** False if the host has no keyboard module. */
    val keyboardShown: Boolean
)

/** Features on the start page. A new feature with its own page adds an entry here. */
private enum class Feature(@StringRes val label: Int, @DrawableRes val icon: Int) {
    Remote(R.string.feature_remote, R.drawable.ic_remote)
}

/**
 * Screen while connected or reconnecting: a start page with one button per feature, each
 * opens the feature's page. Back (arrow or gesture) returns to the start page.
 */
@Composable
fun HomeScreen(controls: Controls, onUnpair: () -> Unit, modifier: Modifier = Modifier) {
    var page by rememberSaveable { mutableStateOf<Feature?>(null) }
    BackHandler(enabled = page != null) { page = null }
    Box(modifier.fillMaxSize().imePadding()) {
        when (page) {
            null -> StartPage(controls.hostName, onOpen = { page = it }, onUnpair = onUnpair)
            Feature.Remote -> RemotePage(controls, onBack = { page = null })
        }
    }
}

/** Top row of a page: optional back arrow, title and actions on the right. */
@Composable
private fun PageHeader(
    title: String,
    onBack: (() -> Unit)?,
    actions: @Composable RowScope.() -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(start = if (onBack == null) 16.dp else 4.dp, end = 4.dp)
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        actions()
    }
}

@Composable
private fun StartPage(hostName: String, onOpen: (Feature) -> Unit, onUnpair: () -> Unit) {
    var confirmUnpair by remember { mutableStateOf(false) }
    if (confirmUnpair) {
        UnpairDialog(hostName, onUnpair, onDismiss = { confirmUnpair = false })
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader(hostName, onBack = null) {
            MoreMenu(onUnpair = { confirmUnpair = true })
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 150.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            items(Feature.entries) { feature ->
                FeatureButton(feature, onClick = { onOpen(feature) })
            }
        }
    }
}

@Composable
private fun FeatureButton(feature: Feature, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        modifier = Modifier
            .fillMaxWidth()
            .height(120.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceContainerHigh)
            .clickable(onClick = onClick)
    ) {
        Icon(
            painterResource(feature.icon),
            contentDescription = null,
            tint = colors.primary,
            modifier = Modifier.size(32.dp)
        )
        Text(stringResource(feature.label), style = MaterialTheme.typography.titleSmall)
    }
}

/** Touchpad with the keyboard. */
@Composable
private fun RemotePage(controls: Controls, onBack: () -> Unit) {
    val keyboardState = rememberKeyboardState()
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.feature_remote), onBack) {
            if (controls.keyboardShown) KeyboardButton(keyboardState)
        }
        TouchpadScreen(controls.pointer, Modifier.weight(1f))
        if (controls.keyboardShown) KeyboardPanel(controls.keyboard, keyboardState)
    }
}

@Composable
private fun MoreMenu(onUnpair: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(painterResource(R.drawable.ic_more), stringResource(R.string.more))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.unpair)) },
                onClick = {
                    expanded = false
                    onUnpair()
                }
            )
        }
    }
}

@Composable
private fun UnpairDialog(hostName: String, onUnpair: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.unpair_title, hostName)) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onUnpair()
            }) { Text(stringResource(R.string.unpair)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}
