package com.securevox.app.presentation.components

import com.kreativekoala.ratingkit.RatingPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class RatingAskTest {
    private val now = 1_800_000_000_000L

    /** The card is due at the first transcription on day 0, before "Enjoying SecureVox?" (3+ successes) can be. */
    @Test fun firstTranscriptionOnDayZeroMayAsk() {
        val state = RatingPolicy.State(firstOpenAt = now - 60_000, moments = 1)
        assertEquals(RatingPolicy.Decision.Ask, RatingPolicy.decide(state, now, RatingAsk.CONFIG, RatingPolicy.Trigger.MOMENT))
    }

    @Test fun frequencyLimitsStayTheLibraryDefaults() {
        val d = RatingPolicy.Config()
        assertEquals(d.maxAttempts, RatingAsk.CONFIG.maxAttempts)
        assertEquals(d.gapsDays, RatingAsk.CONFIG.gapsDays)
        assertEquals(d.errorQuietHours, RatingAsk.CONFIG.errorQuietHours)
    }
}
