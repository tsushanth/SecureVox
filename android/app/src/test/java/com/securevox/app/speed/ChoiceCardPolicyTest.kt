package com.securevox.app.speed

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChoiceCardPolicyTest {
    private val slow = TranscriptionMode.BACKGROUND
    private val fast = TranscriptionMode.INSTANT

    @Test
    fun cardShowsWhenAutomaticSentASlowPhoneToTheOtherMode() {
        assertTrue(ChoiceCardPolicy.visible(ModeChoice.AUTO, hasResult = true, testRunning = false, recommended = slow))
    }

    @Test
    fun cardNeverShowsOnceTheUserPickedInSettings() {
        // The bug: a user on a slow phone who chose Live captions in Settings was still told "We chose ... for you".
        for (choice in listOf(ModeChoice.INSTANT, ModeChoice.BACKGROUND)) {
            assertFalse(ChoiceCardPolicy.visible(choice, hasResult = true, testRunning = false, recommended = slow))
            assertFalse(ChoiceCardPolicy.visible(choice, hasResult = false, testRunning = true, recommended = slow))
            assertFalse(ChoiceCardPolicy.visible(choice, hasResult = false, testRunning = false, recommended = fast))
        }
    }

    @Test
    fun cardStaysHiddenOnAPhoneThatKeepsUp() {
        assertFalse(ChoiceCardPolicy.visible(ModeChoice.AUTO, hasResult = true, testRunning = false, recommended = fast))
    }

    @Test
    fun cardShowsTheCheckingAndSkippedTextWhileAutomaticHasNoResult() {
        assertTrue(ChoiceCardPolicy.visible(ModeChoice.AUTO, hasResult = false, testRunning = false, recommended = slow))
        assertTrue(ChoiceCardPolicy.visible(ModeChoice.AUTO, hasResult = false, testRunning = true, recommended = fast))
        // A re-test running over an old result keeps showing the checking line.
        assertTrue(ChoiceCardPolicy.visible(ModeChoice.AUTO, hasResult = true, testRunning = true, recommended = fast))
    }
}
