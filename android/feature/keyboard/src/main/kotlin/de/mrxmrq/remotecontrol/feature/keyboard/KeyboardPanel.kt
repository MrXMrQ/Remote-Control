package de.mrxmrq.remotecontrol.feature.keyboard

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import de.mrxmrq.remotecontrol.core.network.input.KeyAction
import de.mrxmrq.remotecontrol.core.network.input.KeyboardInput
import de.mrxmrq.remotecontrol.core.ui.RemoteControlTheme
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Whether the keyboard is open. Shared by [KeyboardButton] and [KeyboardPanel]. */
@Stable
class KeyboardState {
    var open by mutableStateOf(false)
        private set

    /** Opened because a text field on the PC got the focus; closes again when it loses it. */
    internal var openedByFocus = false

    fun toggle() {
        open = !open
        openedByFocus = false
    }

    internal fun openForFocus() {
        if (open) return
        open = true
        openedByFocus = true
    }

    internal fun close() {
        open = false
        openedByFocus = false
    }
}

@Composable
fun rememberKeyboardState(): KeyboardState = remember { KeyboardState() }

/** Icon that opens and closes the keyboard, e.g. in a top bar. */
@Composable
fun KeyboardButton(state: KeyboardState, modifier: Modifier = Modifier) {
    IconToggleButton(checked = state.open, onCheckedChange = { state.toggle() }, modifier) {
        Icon(
            painterResource(R.drawable.ic_keyboard),
            contentDescription = stringResource(R.string.keyboard_toggle)
        )
    }
}

/**
 * Keyboard for the connected PC: the phone keyboard plus special keys and sticky modifiers
 * on top of it. Opens by [KeyboardButton] or by itself when a text field on the PC gets the
 * focus. Place it at the bottom of a screen with `imePadding`.
 * Without [keyboard] input is ignored, e.g. while the connection is being restored.
 */
@Composable
fun KeyboardPanel(keyboard: KeyboardInput?, state: KeyboardState, modifier: Modifier = Modifier) {
    val editable by (keyboard?.focusEditable ?: NoFocus).collectAsState()
    DisposableEffect(keyboard) {
        keyboard?.watchFocus(true)
        onDispose { keyboard?.watchFocus(false) }
    }
    LaunchedEffect(editable) {
        if (editable) {
            state.openForFocus()
        } else if (state.openedByFocus) {
            state.close()
        }
    }
    if (state.open) OpenPanel(keyboard ?: NoKeyboard, onClose = state::close, modifier)
}

private val NoFocus: StateFlow<Boolean> = MutableStateFlow(false)

private sealed interface GridKey

/** A key that is pressed; [repeats] while held, like on a real keyboard. */
private class PressKey(val label: String, val code: String, val repeats: Boolean = false) :
    GridKey

private class StickyKey(val key: ModifierKey) : GridKey

/** Two rows, arrows as an inverted T on the right. */
private val ROWS: List<List<GridKey>> = listOf(
    listOf(
        PressKey("Esc", "Escape"),
        PressKey("Tab", "Tab"),
        PressKey("Start", "MetaLeft"),
        PressKey("Del", "Delete", repeats = true),
        PressKey("⌫", Typist.BACKSPACE, repeats = true),
        PressKey("↑", "ArrowUp", repeats = true),
        PressKey("Enter", Typist.ENTER)
    ),
    listOf(
        StickyKey(ModifierKey.Ctrl),
        StickyKey(ModifierKey.Alt),
        StickyKey(ModifierKey.Shift),
        StickyKey(ModifierKey.Win),
        PressKey("←", "ArrowLeft", repeats = true),
        PressKey("↓", "ArrowDown", repeats = true),
        PressKey("→", "ArrowRight", repeats = true)
    )
)

private const val REPEAT_DELAY_MS = 400L
private const val REPEAT_INTERVAL_MS = 50L

/** Longer text is dropped from the field; it only matters for the latest edits. */
private const val MAX_FIELD_LENGTH = 200

private fun emptyField() = TextFieldValue(Typist.SENTINEL, TextRange(Typist.SENTINEL.length))

/**
 * Keeps the sentinel in front and the cursor at the end, because the PC cursor is there too.
 * Leaves the field alone while the phone keyboard composes a word.
 */
private fun TextFieldValue.normalized(): TextFieldValue {
    if (composition != null && text.startsWith(Typist.SENTINEL)) return this
    val clean = Typist.SENTINEL + text.replace(Typist.SENTINEL, "")
    if (clean.length > MAX_FIELD_LENGTH) return emptyField()
    return TextFieldValue(clean, TextRange(clean.length))
}

private fun Set<ModifierKey>.toggled(key: ModifierKey) = if (key in this) this - key else this + key

@Composable
private fun OpenPanel(keyboard: KeyboardInput, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val typist = remember(keyboard) { Typist(keyboard) }
    var modifiers by remember { mutableStateOf(emptySet<ModifierKey>()) }
    var field by remember { mutableStateOf(emptyField()) }
    val focus = remember { FocusRequester() }
    val softKeyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        focus.requestFocus()
        softKeyboard?.show()
    }
    DisposableEffect(Unit) { onDispose { softKeyboard?.hide() } }
    // Closing the phone keyboard (back gesture) closes the panel too.
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var imeWasVisible by remember { mutableStateOf(false) }
    LaunchedEffect(imeVisible) {
        if (imeVisible) {
            imeWasVisible = true
        } else if (imeWasVisible) {
            onClose()
        }
    }

    // A special key moves the PC cursor, so the text in the field no longer matches.
    fun keyDown(key: PressKey) = typist.press(key.code, modifiers)
    fun keyUp() {
        modifiers = emptySet()
        field = emptyField()
    }

    Box(modifier.fillMaxWidth()) {
        // Takes the phone keyboard's input. Invisible: the text shows up on the PC.
        BasicTextField(
            value = field,
            onValueChange = { new ->
                val shortcut = typist.edit(field.text, new.text, modifiers)
                if (new.text != field.text) modifiers = emptySet()
                field = if (shortcut) emptyField() else new.normalized()
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = {
                typist.press(Typist.ENTER, modifiers)
                keyUp()
            }),
            modifier = Modifier.size(1.dp).alpha(0f).focusRequester(focus)
        )
        KeyGrid(
            modifiers = modifiers,
            onToggle = { modifiers = modifiers.toggled(it) },
            onDown = ::keyDown,
            onUp = ::keyUp
        )
    }
}

@Composable
private fun KeyGrid(
    modifiers: Set<ModifierKey>,
    onToggle: (ModifierKey) -> Unit,
    onDown: (PressKey) -> Unit,
    onUp: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        for (row in ROWS) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (key in row) {
                    when (key) {
                        is PressKey -> KeyCap(key, onDown, onUp, Modifier.weight(1f))

                        is StickyKey -> StickyKeyCap(
                            key.key,
                            active = key.key in modifiers,
                            onToggle = onToggle,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun KeyFace(label: String, background: Color, content: Color, modifier: Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(44.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(background)
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1)
    }
}

/** Sends on touch down; keys that repeat are sent again while held. */
@Composable
private fun KeyCap(
    key: PressKey,
    onDown: (PressKey) -> Unit,
    onUp: () -> Unit,
    modifier: Modifier = Modifier
) {
    var pressed by remember { mutableStateOf(false) }
    val down by rememberUpdatedState(onDown)
    val up by rememberUpdatedState(onUp)
    val colors = MaterialTheme.colorScheme
    KeyFace(
        label = key.label,
        background = if (pressed) colors.secondaryContainer else colors.surfaceContainerHighest,
        content = colors.onSurface,
        modifier = modifier.pointerInput(key) {
            coroutineScope {
                awaitEachGesture {
                    awaitFirstDown()
                    pressed = true
                    down(key)
                    val repeat = if (key.repeats) {
                        launch {
                            delay(REPEAT_DELAY_MS)
                            while (true) {
                                down(key)
                                delay(REPEAT_INTERVAL_MS)
                            }
                        }
                    } else {
                        null
                    }
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        repeat?.cancel()
                        pressed = false
                        up()
                    }
                }
            }
        }
    )
}

/** Sticky modifier: highlighted while it waits for the next key. */
@Composable
private fun StickyKeyCap(
    key: ModifierKey,
    active: Boolean,
    onToggle: (ModifierKey) -> Unit,
    modifier: Modifier = Modifier
) {
    val toggle by rememberUpdatedState(onToggle)
    val colors = MaterialTheme.colorScheme
    KeyFace(
        label = key.name,
        background = if (active) colors.primary else colors.surfaceContainerHighest,
        content = if (active) colors.onPrimary else colors.onSurface,
        modifier = modifier.pointerInput(key) {
            awaitEachGesture {
                awaitFirstDown()
                toggle(key)
            }
        }
    )
}

/** Takes the input while the connection is being restored. */
private object NoKeyboard : KeyboardInput {
    override fun key(code: String, action: KeyAction) = Unit

    override fun combo(codes: List<String>) = Unit

    override fun text(text: String) = Unit

    override val focusEditable: StateFlow<Boolean> = NoFocus

    override fun watchFocus(on: Boolean) = Unit
}

@Preview(showBackground = true)
@Composable
private fun KeyGridPreview() {
    RemoteControlTheme {
        KeyGrid(setOf(ModifierKey.Ctrl), onToggle = {}, onDown = {}, onUp = {})
    }
}
