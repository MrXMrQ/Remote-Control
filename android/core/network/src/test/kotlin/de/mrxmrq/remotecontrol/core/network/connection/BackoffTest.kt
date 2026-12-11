package de.mrxmrq.remotecontrol.core.network.connection

import kotlin.random.Random
import org.junit.Assert.assertTrue
import org.junit.Test

class BackoffTest {
    @Test
    fun doublesUpToTheLimit() {
        val backoff = Backoff(firstMs = 500, maxMs = 10_000, random = Random(1))
        val bases = listOf(500L, 1_000, 2_000, 4_000, 8_000, 10_000, 10_000)
        for (base in bases) assertAround(base, backoff.next())
    }

    @Test
    fun startsOverAfterReset() {
        val backoff = Backoff(firstMs = 500, maxMs = 10_000, random = Random(2))
        repeat(5) { backoff.next() }
        backoff.reset()
        assertAround(500, backoff.next())
    }

    private fun assertAround(base: Long, actual: Long) {
        assertTrue("$actual not within 20 % of $base", actual in base * 4 / 5..base * 6 / 5)
    }
}
