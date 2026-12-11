package de.mrxmrq.remotecontrol.feature.touchpad

import android.os.Build
import android.view.InputDevice
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import de.mrxmrq.remotecontrol.core.network.input.ButtonAction
import de.mrxmrq.remotecontrol.core.network.input.PointerButton
import de.mrxmrq.remotecontrol.core.network.input.PointerInput
import de.mrxmrq.remotecontrol.core.ui.RemoteControlTheme

/**
 * Touchpad for the connected PC: touch surface and left, middle and right buttons.
 * Without [pointer] the connection is being restored: the touchpad shows that and ignores input.
 */
@Composable
fun TouchpadScreen(
    hostName: String,
    pointer: PointerInput?,
    onUnpair: () -> Unit,
    modifier: Modifier = Modifier
) {
    KeepScreenOnWithFastTouch()
    val input = pointer ?: NoInput
    var confirmUnpair by remember { mutableStateOf(false) }
    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text(stringResource(R.string.touchpad_unpair_title, hostName)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnpair = false
                    onUnpair()
                }) { Text(stringResource(R.string.touchpad_unpair)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnpair = false }) {
                    Text(stringResource(R.string.touchpad_cancel))
                }
            }
        )
    }
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = hostName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 4.dp)
            )
            TextButton(onClick = { confirmUnpair = true }) {
                Text(stringResource(R.string.touchpad_unpair))
            }
        }
        if (pointer == null) {
            Text(
                text = stringResource(R.string.touchpad_reconnecting),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
        TouchSurface(input, Modifier.weight(1f).fillMaxWidth())
        Row(
            modifier = Modifier.fillMaxWidth().height(72.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ClickButton(
                stringResource(R.string.touchpad_left),
                PointerButton.Left,
                input,
                Modifier.weight(1f)
            )
            ClickButton(
                stringResource(R.string.touchpad_middle),
                PointerButton.Middle,
                input,
                Modifier.weight(0.6f)
            )
            ClickButton(
                stringResource(R.string.touchpad_right),
                PointerButton.Right,
                input,
                Modifier.weight(1f)
            )
        }
    }
}

/** Takes the input while the connection is being restored. */
private object NoInput : PointerInput {
    override fun motion(dx: Float, dy: Float, scrollX: Float, scrollY: Float, timeUs: Long) = Unit

    override fun button(button: PointerButton, action: ButtonAction) = Unit
}

/**
 * Keeps the screen on while the touchpad is shown. Asks for touch events as they arrive
 * instead of once per frame, so motion is sent at the touch sample rate (Android 11+).
 */
@Composable
private fun KeepScreenOnWithFastTouch() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            view.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_POINTER)
        }
        onDispose {
            view.keepScreenOn = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) view.requestUnbufferedDispatch(0)
        }
    }
}

@Composable
private fun TouchSurface(pointer: PointerInput, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            // Keeps the system back gesture from taking swipes that start at the screen edge.
            .systemGestureExclusion()
            .pointerInput(pointer) {
                val gestures = TouchpadGestures(pointer)
                val dpPerPx = 1f / density
                awaitPointerEventScope {
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            var timeMs = 0L
                            for (change in event.changes) {
                                val id = change.id.value
                                val x = change.position.x * dpPerPx
                                val y = change.position.y * dpPerPx
                                timeMs = change.uptimeMillis
                                when {
                                    change.changedToDownIgnoreConsumed() ->
                                        gestures.down(id, x, y, timeMs)

                                    change.changedToUpIgnoreConsumed() -> {
                                        gestures.move(id, x, y)
                                        gestures.up(id, timeMs)
                                    }

                                    change.pressed -> gestures.move(id, x, y)
                                }
                                change.consume()
                            }
                            gestures.endFrame(timeMs)
                        }
                    } finally {
                        gestures.cancel()
                    }
                }
            }
    )
}

/** Holds the button while pressed, so it also works for dragging with another finger. */
@Composable
private fun ClickButton(
    label: String,
    button: PointerButton,
    pointer: PointerInput,
    modifier: Modifier = Modifier
) {
    var pressed by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(16.dp))
            .background(if (pressed) colors.secondaryContainer else colors.surfaceContainerHigh)
            .pointerInput(pointer, button) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pointer.button(button, ButtonAction.Down)
                    pressed = true
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        pointer.button(button, ButtonAction.Up)
                        pressed = false
                    }
                }
            }
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

@Preview(showBackground = true)
@Composable
private fun TouchpadScreenPreview() {
    RemoteControlTheme {
        TouchpadScreen(
            hostName = "PC-MARVIN",
            pointer = NoInput,
            onUnpair = {}
        )
    }
}
