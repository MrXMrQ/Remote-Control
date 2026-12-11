package de.mrxmrq.remotecontrol.core.network.connection

import kotlin.random.Random

/**
 * Waiting times between connection attempts: doubles from [firstMs] up to [maxMs].
 * Each value varies by up to 20 %, so several phones do not retry in lockstep.
 */
internal class Backoff(
    private val firstMs: Long = 500,
    private val maxMs: Long = 10_000,
    private val random: Random = Random.Default
) {
    private var attempts = 0

    fun next(): Long {
        val base = (firstMs shl attempts.coerceAtMost(MAX_SHIFT)).coerceAtMost(maxMs)
        attempts++
        return base + random.nextLong(-base / 5, base / 5 + 1)
    }

    fun reset() {
        attempts = 0
    }

    private companion object {
        const val MAX_SHIFT = 20
    }
}
