package de.mrxmrq.remotecontrol.core.network.input

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyboardInputTest {
    @Test
    fun longTextIsSplit() {
        assertEquals(listOf("abc", "de"), "abcde".chunkedByCodePoints(3))
    }

    @Test
    fun surrogatePairIsNotCut() {
        val emoji = "😀"
        assertEquals(listOf("ab", "${emoji}c"), "ab${emoji}c".chunkedByCodePoints(3))
    }

    @Test
    fun emptyTextHasNoParts() {
        assertEquals(emptyList<String>(), "".chunkedByCodePoints(3))
    }
}
