package de.mrxmrq.remotecontrol.core.network.input

import kotlinx.coroutines.flow.StateFlow

enum class KeyAction(val wire: String) { Down("down"), Up("up"), Press("press") }

/**
 * Keyboard input for the connected PC, see docs/PROTOCOL.md (Keyboard).
 * Keys are W3C `KeyboardEvent.code` values, e.g. `KeyC`, `Enter`, `ControlLeft`.
 * Called from the UI thread, never blocks. Messages go out in the order called.
 */
interface KeyboardInput {
    fun key(code: String, action: KeyAction = KeyAction.Press)

    /** Presses [codes] in order and releases them in reverse order, e.g. Ctrl+C. */
    fun combo(codes: List<String>)

    /** Types [text] as Unicode, independent of the PC keyboard layout. */
    fun text(text: String)

    /** True while a text field on the PC has the focus. Only updated while [watchFocus] is on. */
    val focusEditable: StateFlow<Boolean>

    /** Asks the host for focus reports. The host only watches the focus while asked. */
    fun watchFocus(on: Boolean)

    companion object {
        const val MODULE = "keyboard"
        const val VERSION = 1

        /** Longest text in one `keyboard.text` message. */
        const val MAX_TEXT = 4096
    }
}

/** Splits into parts of at most [size] chars (at least 2) without cutting a surrogate pair. */
internal fun String.chunkedByCodePoints(size: Int): List<String> {
    require(size >= 2)
    val parts = ArrayList<String>(length / size + 1)
    var start = 0
    while (start < length) {
        var end = minOf(start + size, length)
        if (end < length && this[end - 1].isHighSurrogate()) end--
        parts += substring(start, end)
        start = end
    }
    return parts
}
