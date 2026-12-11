package de.mrxmrq.remotecontrol.feature.keyboard

import de.mrxmrq.remotecontrol.core.network.input.KeyAction
import de.mrxmrq.remotecontrol.core.network.input.KeyboardInput
import de.mrxmrq.remotecontrol.feature.keyboard.Typist.Companion.SENTINEL
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TypistTest {
    private val events = mutableListOf<String>()
    private val typist = Typist(
        object : KeyboardInput {
            override fun key(code: String, action: KeyAction) {
                events += "key $code ${action.wire}"
            }

            override fun combo(codes: List<String>) {
                events += "combo ${codes.joinToString("+")}"
            }

            override fun text(text: String) {
                events += "text $text"
            }

            override val focusEditable = MutableStateFlow(false)

            override fun watchFocus(on: Boolean) = Unit
        }
    )

    @Test
    fun typedCharactersAreSentAsText() {
        typist.edit(SENTINEL, SENTINEL + "H", emptySet())
        typist.edit(SENTINEL + "H", SENTINEL + "Hä", emptySet())
        assertEquals(listOf("text H", "text ä"), events)
    }

    @Test
    fun deletedCharactersAreSentAsBackspace() {
        typist.edit(SENTINEL + "abc", SENTINEL + "a", emptySet())
        assertEquals(listOf("key Backspace press", "key Backspace press"), events)
    }

    @Test
    fun backspaceInAnEmptyFieldDeletesTheSentinel() {
        typist.edit(SENTINEL, "", emptySet())
        assertEquals(listOf("key Backspace press"), events)
    }

    @Test
    fun autocorrectReplacesTheChangedPart() {
        typist.edit(SENTINEL + "teh", SENTINEL + "the ", emptySet())
        assertEquals(
            listOf("key Backspace press", "key Backspace press", "text he "),
            events
        )
    }

    @Test
    fun emojiCountsAsOneCharacter() {
        typist.edit(SENTINEL + "a😀", SENTINEL + "a", emptySet())
        assertEquals(listOf("key Backspace press"), events)
    }

    @Test
    fun changedEmojiIsNotCutInHalf() {
        typist.edit(SENTINEL + "😀", SENTINEL + "😁", emptySet())
        assertEquals(listOf("key Backspace press", "text 😁"), events)
    }

    @Test
    fun newlineBecomesEnter() {
        typist.edit(SENTINEL, SENTINEL + "a\nb", emptySet())
        assertEquals(listOf("text a", "key Enter press", "text b"), events)
    }

    @Test
    fun letterWithModifiersIsAShortcut() {
        val shortcut = typist.edit(
            SENTINEL,
            SENTINEL + "C",
            setOf(ModifierKey.Shift, ModifierKey.Ctrl)
        )
        assertTrue(shortcut)
        assertEquals(listOf("combo ControlLeft+ShiftLeft+KeyC"), events)
    }

    @Test
    fun otherCharactersWithModifiersAreText() {
        val shortcut = typist.edit(SENTINEL, SENTINEL + "ß", setOf(ModifierKey.Ctrl))
        assertFalse(shortcut)
        assertEquals(listOf("text ß"), events)
    }

    @Test
    fun specialKeyWithModifiersIsACombo() {
        typist.press("Tab", setOf(ModifierKey.Alt))
        typist.press("Escape", emptySet())
        assertEquals(listOf("combo AltLeft+Tab", "key Escape press"), events)
    }

    @Test
    fun codes() {
        assertEquals("KeyA", Typist.codeOf("a"))
        assertEquals("Digit7", Typist.codeOf("7"))
        assertEquals("Space", Typist.codeOf(" "))
        assertEquals(null, Typist.codeOf("ab"))
    }
}
