package com.securevox.app.feedback

import com.kreativekoala.ratingkit.RatingEvent
import com.kreativekoala.ratingkit.RatingEvent.Source
import com.kreativekoala.usersignal.LifecycleEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RatingCountersTest {
    @Test fun reviewCardEventsBecomeCounters() {
        assertEquals("rating_ask" to LifecycleEvent.SHOWN, RatingCounters.forRating(RatingEvent.AskAttempted(Source.TRACK_ACTION, 1)))
        assertEquals("rating_card" to LifecycleEvent.SHOWN, RatingCounters.forRating(RatingEvent.FlowResult(Source.TRACK_ACTION, 1500, true)))
        assertEquals("rating_card" to LifecycleEvent.IGNORED, RatingCounters.forRating(RatingEvent.FlowResult(Source.TRACK_ACTION, 80, false)))
        assertEquals("rating_request_failed" to LifecycleEvent.SHOWN, RatingCounters.forRating(RatingEvent.FlowRequestFailed(Source.TRACK_ACTION)))
        assertNull(RatingCounters.forRating(RatingEvent.MomentRecorded(Source.TRACK_ACTION, 2)))
        assertNull(RatingCounters.forRating(RatingEvent.Eligible(Source.TRACK_ACTION)))
        assertNull(RatingCounters.forRating(RatingEvent.Blocked(Source.TRACK_ACTION, RatingEvent.BlockReason.TOO_EARLY)))
    }

    @Test fun enjoyAnswersBecomeCounters() {
        assertEquals("enjoy" to LifecycleEvent.SHOWN, RatingCounters.forEnjoy("enjoy_prompt_shown"))
        assertEquals("enjoy_yes" to LifecycleEvent.ANSWERED, RatingCounters.forEnjoy("enjoy_yes"))
        assertEquals("enjoy_no" to LifecycleEvent.ANSWERED, RatingCounters.forEnjoy("enjoy_no"))
        assertEquals("enjoy" to LifecycleEvent.DISMISSED, RatingCounters.forEnjoy("enjoy_dismissed"))
        assertNull(RatingCounters.forEnjoy("enjoy_feedback_sent"))
    }

    @Test fun triggersPassTheServerPattern() {
        val events = listOf(
            RatingEvent.AskAttempted(Source.TRACK_ACTION, 1),
            RatingEvent.FlowResult(Source.TRACK_ACTION, 1500, true),
            RatingEvent.FlowRequestFailed(Source.TRACK_ACTION),
        )
        val triggers = events.mapNotNull { RatingCounters.forRating(it)?.first } +
            listOf("enjoy_prompt_shown", "enjoy_yes", "enjoy_no", "enjoy_dismissed").mapNotNull { RatingCounters.forEnjoy(it)?.first }
        for (t in triggers) assertTrue(t, Regex("^[A-Za-z0-9][A-Za-z0-9_.-]{0,47}$").matches(t))
    }

    @Test fun wiredInApplication() {
        val app = File("src/main/java/com/securevox/app/SecureVoxApp.kt").readText()
        val init = app.indexOf("RatingCounters.init(this)")
        assertTrue(init > app.indexOf("Enjoy.init(") && init > app.indexOf("RatingKit.init("))
        // One RatingKit listener feeds both the on-phone ledger and the counters.
        val listener = app.indexOf("RatingKit.setEventListener")
        assertTrue(listener > 0 && app.indexOf("RatingCounters.onRating(event)") > listener && app.indexOf("ratingSeam::onEvent") > listener)
        assertEquals(1, Regex("RatingKit\\.setEventListener").findAll(app).count())
    }
}
