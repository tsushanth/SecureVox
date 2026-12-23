package com.securevox.app.presentation.components

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnjoyMomentTest {
    @After fun tearDown() = EnjoyMoment.resetForTest()

    @Test fun notOfferedBeforeATranscriptionFinishedThisSession() {
        EnjoyMoment.resetForTest()
        assertFalse(EnjoyMoment.shouldOffer(ready = true))
    }

    @Test fun offeredOnACalmScreenAfterATranscriptionFinished() {
        EnjoyMoment.markFinished()
        assertTrue(EnjoyMoment.shouldOffer(ready = true))
    }

    @Test fun neverOfferedWhileTheScreenIsBusy() {
        EnjoyMoment.markFinished()
        assertFalse(EnjoyMoment.shouldOffer(ready = false))
    }

    @Test fun waitsLongerThanTheRatingAskSoTheReviewCardGoesFirst() {
        assertTrue(EnjoyMoment.DELAY_MS > 1_500L)
    }

    @Test fun placementsAreValidModuleIds() {
        val pattern = Regex("[a-z0-9_]{1,40}")
        listOf(EnjoyMoment.PLACEMENT_LIST, EnjoyMoment.PLACEMENT_TRANSCRIPT).forEach { assertTrue(it, pattern.matches(it)) }
        assertEquals(2, setOf(EnjoyMoment.PLACEMENT_LIST, EnjoyMoment.PLACEMENT_TRANSCRIPT).size)
    }

    /** Each finished transcription records both successes; the library owns eligibility (no app-side thresholds). */
    @Test fun everyFinishedTranscriptionRecordsTheSuccessAndNoOverride() {
        val worker = java.io.File("src/main/java/com/securevox/app/service/TranscriptionWorker.kt").readText()
        assertTrue(worker.indexOf("RatingKit.recordSuccess(applicationContext)") < worker.indexOf("EnjoyMoment.onTranscriptionFinished(applicationContext)"))
        val app = java.io.File("src/main/java/com/securevox/app/SecureVoxApp.kt").readText()
        for (k in listOf("minSuccesses", "minDistinctDays", "totalSuccesses")) assertFalse(k, app.contains("$k ="))
    }
}
