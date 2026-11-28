package com.securevox.app.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GenerationsTest {
    @Test
    fun aNewRequestAlwaysGetsAHigherGeneration() {
        assertEquals(1_000L, Generations.next(null, 1_000L))
        assertEquals(1_001L, Generations.next(1_000L, 1_000L)) // same millisecond
        assertEquals(5_001L, Generations.next(5_000L, 1_000L)) // clock went backwards
        assertTrue(Generations.next(1_000L, 2_000L) > 1_000L)
    }

    @Test
    fun aRequestStandsDownWhenItsRowIsGoneOrBelongsToANewerRequest() {
        assertTrue(Generations.isSuperseded(null, 5L))        // cancelled or deleted while queued
        assertTrue(Generations.isSuperseded(7L, 5L))          // re-transcribed meanwhile
        assertFalse(Generations.isSuperseded(5L, 5L))         // its own job
    }

    @Test
    fun aRequestWithoutAGenerationAdoptsTheRowItFinds() {
        // Requests queued by an older app version carry no generation: they run against the row if there is one.
        assertFalse(Generations.isSuperseded(7L, Generations.NONE))
        assertTrue(Generations.isSuperseded(null, Generations.NONE))
    }
}
