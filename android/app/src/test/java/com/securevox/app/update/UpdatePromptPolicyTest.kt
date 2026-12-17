package com.securevox.app.update

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePromptPolicyTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L

    private fun ask(
        installerIsPlay: Boolean = true,
        updateAvailable: Boolean = true,
        flexibleAllowed: Boolean = true,
        stalenessDays: Int? = 3,
        versionCode: Int = 48,
        lastPromptedVersion: Int = 0,
        lastPromptedAtMillis: Long = 0L,
        nowMillis: Long = now,
        canInterrupt: Boolean = true,
    ) = UpdatePromptPolicy.shouldPrompt(
        installerIsPlay, updateAvailable, flexibleAllowed, stalenessDays, versionCode,
        lastPromptedVersion, lastPromptedAtMillis, nowMillis, canInterrupt
    )

    @After fun reset() {
        ActiveWork.recording = false
        ActiveWork.playing = false
        ActiveWork.setupOnScreen = false
    }

    @Test fun promptsWhenEverythingIsMet() = assertTrue(ask())

    @Test fun neverOutsidePlay() = assertFalse(ask(installerIsPlay = false))

    @Test fun needsAnUpdate() = assertFalse(ask(updateAvailable = false))

    @Test fun needsFlexibleToBeAllowed() = assertFalse(ask(flexibleAllowed = false))

    @Test fun waitsTwoDaysAfterRelease() {
        assertFalse(ask(stalenessDays = 0))
        assertFalse(ask(stalenessDays = 1))
        assertTrue(ask(stalenessDays = 2))
        assertTrue(ask(stalenessDays = 40))
    }

    @Test fun unknownStalenessCounts() = assertTrue(ask(stalenessDays = null))

    @Test fun sameVersionIsNotOfferedAgainWithinSevenDays() {
        assertFalse(ask(lastPromptedVersion = 48, lastPromptedAtMillis = now - 1 * day))
        assertFalse(ask(lastPromptedVersion = 48, lastPromptedAtMillis = now - 7 * day + 1))
    }

    @Test fun sameVersionIsOfferedAgainAfterSevenDays() {
        assertTrue(ask(lastPromptedVersion = 48, lastPromptedAtMillis = now - 7 * day))
        assertTrue(ask(lastPromptedVersion = 48, lastPromptedAtMillis = now - 30 * day))
    }

    @Test fun aNewerVersionIsOfferedEvenIfTheOldOneWasOfferedToday() {
        assertTrue(ask(versionCode = 49, lastPromptedVersion = 48, lastPromptedAtMillis = now - 1000))
    }

    @Test fun aClockSetBackDoesNotRePrompt() {
        assertFalse(ask(lastPromptedVersion = 48, lastPromptedAtMillis = now + 3 * day))
    }

    @Test fun busyAppIsNotInterrupted() = assertFalse(ask(canInterrupt = false))

    @Test fun canInterruptDefaultsToTrue() {
        assertTrue(UpdatePromptPolicy.shouldPrompt(true, true, true, 3, 48, 0, 0L, now))
    }

    @Test fun everyRuleIsRequired() {
        // Flip each condition alone: any one failing blocks the prompt.
        val blockers = listOf(
            ask(installerIsPlay = false), ask(updateAvailable = false), ask(flexibleAllowed = false),
            ask(stalenessDays = 1), ask(lastPromptedVersion = 48, lastPromptedAtMillis = now), ask(canInterrupt = false)
        )
        assertTrue(blockers.none { it })
    }

    // canInterrupt as the app computes it.

    @Test fun idleAppCanBeInterrupted() = assertTrue(ActiveWork.canInterrupt(lockScreenShowing = false))

    @Test fun recordingBlocksThePrompt() {
        ActiveWork.recording = true
        assertFalse(ActiveWork.canInterrupt(lockScreenShowing = false))
    }

    @Test fun playbackBlocksThePrompt() {
        ActiveWork.playing = true
        assertFalse(ActiveWork.canInterrupt(lockScreenShowing = false))
    }

    @Test fun setupScreenBlocksThePrompt() {
        ActiveWork.setupOnScreen = true
        assertFalse(ActiveWork.canInterrupt(lockScreenShowing = false))
    }

    @Test fun lockScreenBlocksThePrompt() = assertFalse(ActiveWork.canInterrupt(lockScreenShowing = true))

    @Test fun constantsMatchTheSpec() {
        assertEquals(2, UpdatePromptPolicy.MIN_STALENESS_DAYS)
        assertEquals(7 * day, UpdatePromptPolicy.REPROMPT_WINDOW_MS)
        assertEquals(4, UpdatePromptPolicy.IMMEDIATE_PRIORITY)
        assertEquals("com.android.vending", UpdatePromptPolicy.PLAY_INSTALLER)
        assertFalse(InAppUpdater.ALLOW_IMMEDIATE)
    }
}
