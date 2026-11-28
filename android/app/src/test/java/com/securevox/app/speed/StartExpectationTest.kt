package com.securevox.app.speed

import org.junit.Assert.assertEquals
import org.junit.Test

class StartExpectationTest {
    private fun c(charging: Boolean = false, low: Boolean = false, saver: Boolean = false, storage: Boolean = false, only: Boolean = false) =
        JobMachine.Conditions(charging, low, saver, storage, only)

    private fun of(conditions: JobMachine.Conditions, behind: Boolean = false, mode: TranscriptionMode = TranscriptionMode.BACKGROUND) =
        StartExpectations.of(mode, conditions, behind)

    @Test
    fun aNoteThatStartsNowGetsAnEstimate() {
        assertEquals(StartExpectation.IMMEDIATE, of(c()))
        assertEquals(StartExpectation.IMMEDIATE, of(c(charging = true, only = true)))
    }

    @Test
    fun onlyWhileChargingOnBatteryWaitsForTheCharger() {
        // "Only while charging" is the path the review found promised an estimate it could not keep.
        assertEquals(StartExpectation.WAITS_FOR_CHARGER, of(c(only = true)))
    }

    @Test
    fun otherDeferredStartsSayWhy() {
        assertEquals(StartExpectation.WAITS_FOR_BATTERY, of(c(low = true)))
        assertEquals(StartExpectation.WAITS_FOR_SAVER_OFF, of(c(saver = true)))
        assertEquals(StartExpectation.WAITS_FOR_STORAGE, of(c(storage = true, charging = true)))
    }

    @Test
    fun aNoteBehindOthersIsQueuedNotPromised() {
        assertEquals(StartExpectation.QUEUED_BEHIND, of(c(), behind = true))
        // A condition outranks the queue as the reason shown.
        assertEquals(StartExpectation.WAITS_FOR_CHARGER, of(c(only = true), behind = true))
    }

    @Test
    fun instantNotesAlwaysStartNow() {
        assertEquals(StartExpectation.IMMEDIATE, of(c(only = true, low = true), behind = true, mode = TranscriptionMode.INSTANT))
    }
}
