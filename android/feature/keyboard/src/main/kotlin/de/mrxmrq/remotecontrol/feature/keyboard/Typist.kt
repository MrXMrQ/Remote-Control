package de.mrxmrq.remotecontrol.feature.keyboard

import de.mrxmrq.remotecontrol.core.network.input.KeyAction
import de.mrxmrq.remotecontrol.core.network.input.KeyboardInput

/** Sticky modifiers: tapped once, they apply to the next key. */
enum class ModifierKey(val code: String) {
    Ctrl("ControlLeft"),
    Alt("AltLeft"),
    Shift("ShiftLeft"),
    Win("MetaLeft")
}

/**
 * Turns edits of the app's text field into keyboard input. The field stands for the text just
 * typed on the PC: an edit is sent as Backspace presses for removed characters and Unicode text
 * for new ones. That way autocorrect and suggestions of the phone keyboard work as well.
 */
class Typist(private val keyboard: KeyboardInput) {
    /**
     * Sends the edit from [old] to [new]. With [modifiers], a single typed letter, digit or space
     * becomes a shortcut, e.g. Ctrl + c is Ctrl+C. Returns true if it was sent as a shortcut,
     * then the character does not belong into the field.
     */
    fun edit(old: String, new: String, modifiers: Set<ModifierKey>): Boolean {
        val prefix = commonPrefix(old, new)
        val deleted = old.codePointCount(prefix, old.length)
        val inserted = new.substring(prefix).replace(SENTINEL, "")
        if (modifiers.isNotEmpty() && deleted == 0) {
            val code = codeOf(inserted)
            if (code != null) {
                keyboard.combo(modifiers.sorted().map { it.code } + code)
                return true
            }
        }
        repeat(deleted) { keyboard.key(BACKSPACE) }
        inserted.split('\n').forEachIndexed { index, line ->
            if (index > 0) keyboard.key(ENTER)
            if (line.isNotEmpty()) keyboard.text(line)
        }
        return false
    }

    /** Presses a key, with [modifiers] as one combo. */
    fun press(code: String, modifiers: Set<ModifierKey>) {
        if (modifiers.isEmpty()) {
            keyboard.key(code, KeyAction.Press)
        } else {
            keyboard.combo(modifiers.sorted().map { it.code } + code)
        }
    }

    companion object {
        /**
         * Invisible first character of the field. The phone keyboard only reports Backspace as
         * an edit if there is something to delete, so the field is never really empty.
         */
        const val SENTINEL = "​"

        const val BACKSPACE = "Backspace"
        const val ENTER = "Enter"

        /** Length of the common start, without cutting a surrogate pair. */
        internal fun commonPrefix(a: String, b: String): Int {
            var i = 0
            val max = minOf(a.length, b.length)
            while (i < max && a[i] == b[i]) i++
            if (i > 0 && a[i - 1].isHighSurrogate()) i--
            return i
        }

        /** Key code of a single letter, digit or space, null for anything else. */
        internal fun codeOf(text: String): String? {
            if (text.length != 1) return null
            val c = text[0]
            return when (c) {
                in 'a'..'z' -> "Key${c.uppercaseChar()}"
                in 'A'..'Z' -> "Key$c"
                in '0'..'9' -> "Digit$c"
                ' ' -> "Space"
                else -> null
            }
        }
    }
}
