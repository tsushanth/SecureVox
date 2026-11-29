package com.securevox.app.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveCaptionsSettingTest {
    private val ON = ModeChoice.INSTANT
    private val OFF = ModeChoice.BACKGROUND
    private val AUTO = ModeChoice.AUTO

    // --- migration: the earlier speed choice and the earlier "Live captions" switch become one setting ---

    @Test
    fun migrationMatrixKeepsTheSavedChoiceExactly() {
        // saved choice x earlier captions switch (null = never touched, which meant on)
        val expected = mapOf(
            "instant" to ON, "background" to OFF, "auto" to AUTO, null to AUTO, "garbage" to AUTO
        )
        for ((saved, want) in expected) {
            assertEquals("saved=$saved, switch untouched", want, LiveCaptionsSetting.migrate(saved, null))
            assertEquals("saved=$saved, switch on", want, LiveCaptionsSetting.migrate(saved, true))
        }
    }

    @Test
    fun captionsTheUserSwitchedOffStayOffWhateverTheSpeedChoiceWas() {
        for (saved in listOf("instant", "background", "auto", null, "garbage")) {
            assertEquals("saved=$saved", OFF, LiveCaptionsSetting.migrate(saved, false))
        }
    }

    // --- the value the switch shows: choice x speed test (present fast, present slow, timed out, absent or failed) x low-RAM phone ---

    private data class Probe(val name: String, val rtf: Double?)

    private val probes = listOf(Probe("fast", 0.4), Probe("slow", 1.2), Probe("timed out (lower bound)", 40.0), Probe("absent", null), Probe("failed (no result stored)", null))

    @Test
    fun anExplicitAnswerWinsOverEveryProbeResult() {
        for (p in probes) for (lowRam in listOf(false, true)) {
            assertTrue("on / ${p.name} / lowRam=$lowRam", LiveCaptionsSetting.effectiveOn(ON, p.rtf, lowRam))
            assertFalse("off / ${p.name} / lowRam=$lowRam", LiveCaptionsSetting.effectiveOn(OFF, p.rtf, lowRam))
        }
    }

    @Test
    fun automaticFollowsTheSpeedTestAndStaysOnWithoutOne() {
        assertTrue(LiveCaptionsSetting.effectiveOn(AUTO, 0.4, false))
        assertFalse(LiveCaptionsSetting.effectiveOn(AUTO, 1.2, false))
        assertFalse(LiveCaptionsSetting.effectiveOn(AUTO, 40.0, false)) // timed out: lower bound, slow
        assertTrue("no result: captions stay on as they always were", LiveCaptionsSetting.effectiveOn(AUTO, null, false))
        assertTrue(LiveCaptionsSetting.effectiveOn(AUTO, null, true))
        // The thresholds are unchanged: 0.7, and 0.5 on a low-RAM phone.
        assertTrue(LiveCaptionsSetting.effectiveOn(AUTO, SpeedPolicy.INSTANT_MAX_RTF, false))
        assertFalse(LiveCaptionsSetting.effectiveOn(AUTO, SpeedPolicy.INSTANT_MAX_RTF + 0.01, false))
        assertTrue(LiveCaptionsSetting.effectiveOn(AUTO, SpeedPolicy.INSTANT_MAX_RTF_LOW_RAM, true))
        assertFalse(LiveCaptionsSetting.effectiveOn(AUTO, 0.6, true))
    }

    @Test
    fun theSwitchAndTheModeANoteRunsInNeverDisagree() {
        // Captions on <=> a note runs the way it always did (Instant); captions off <=> the pausing, queued way.
        for (choice in ModeChoice.entries) for (p in probes) for (lowRam in listOf(false, true)) {
            val captionsOn = LiveCaptionsSetting.effectiveOn(choice, p.rtf, lowRam)
            val mode = if (choice == AUTO) SpeedPolicy.autoMode(p.rtf, lowRam) else SpeedPolicy.decide(p.rtf, lowRam, choice)
            assertEquals("$choice / ${p.name} / lowRam=$lowRam", captionsOn, mode == TranscriptionMode.INSTANT)
        }
    }

    @Test
    fun theSwitchSavesTheUsersOwnAnswer() {
        assertEquals(ON, LiveCaptionsSetting.choiceFor(true))
        assertEquals(OFF, LiveCaptionsSetting.choiceFor(false))
    }

    // --- the one line: only when Automatic itself turned captions off ---

    @Test
    fun theSlowPhoneLineShowsOnlyWhenAutomaticTurnedCaptionsOff() {
        fun visible(choice: ModeChoice, hasResult: Boolean, running: Boolean, rtf: Double?) =
            LiveCaptionsSetting.slowPhoneNoteVisible(choice, hasResult, running, rtf, false)
        assertTrue(visible(AUTO, true, false, 1.2))
        assertFalse("a phone that keeps up", visible(AUTO, true, false, 0.4))
        assertFalse("no result yet", visible(AUTO, false, false, null))
        assertFalse("a test running over the result", visible(AUTO, true, true, 1.2))
        // Whoever chose for themselves is never told "we turned it off".
        for (choice in listOf(ON, OFF)) for (rtf in listOf(0.4, 1.2, null)) assertFalse("$choice $rtf", visible(choice, true, false, rtf))
    }

    // --- the pause rule (unchanged): pauses only when the phone is not charging ---

    @Test
    fun lowBatteryAndBatterySaverPauseOnlyWhenUnplugged() {
        fun c(charging: Boolean = false, low: Boolean = false, saver: Boolean = false, storage: Boolean = false, only: Boolean = false) =
            JobMachine.Conditions(charging, low, saver, storage, only)
        assertEquals(PauseReason.LOW_BATTERY, JobMachine.pauseReason(c(low = true)))
        assertEquals(PauseReason.POWER_SAVER, JobMachine.pauseReason(c(saver = true)))
        assertNull(JobMachine.pauseReason(c(charging = true, low = true, saver = true)))
        assertEquals(PauseReason.STORAGE_LOW, JobMachine.pauseReason(c(charging = true, storage = true)))
        assertNull(JobMachine.pauseReason(c()))
    }
}
