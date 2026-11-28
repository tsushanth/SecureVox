package com.securevox.app.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PauseBackoffTest {
    private val minute = 60_000L

    @Test
    fun growsExponentiallyToAFifteenMinuteCap() {
        assertEquals(listOf(1 * minute, 2 * minute, 4 * minute, 8 * minute, 15 * minute, 15 * minute, 15 * minute),
            (1..7).map { PauseBackoff.delayMs(it) })
    }

    @Test
    fun neverExceedsTheCapEvenForHugeCountsAndNeverGoesNegative() {
        for (n in listOf(0, -3, 20, 63, 64, 1000, Int.MAX_VALUE)) {
            val d = PauseBackoff.delayMs(n)
            assertTrue("$n -> $d", d in minute..PauseBackoff.CAP_MS)
        }
    }

    @Test
    fun theFirstPauseWaitsOneMinute() = assertEquals(minute, PauseBackoff.delayMs(1))
}
