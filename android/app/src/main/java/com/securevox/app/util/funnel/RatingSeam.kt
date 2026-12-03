package com.securevox.app.util.funnel

import com.kreativekoala.ratingkit.RatingEvent
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The seam between the rating prompt library ("RatingKit") and the ledger. SecureVoxApp.onCreate passes the library's
 * events through [toFunnelEvent] into [RatingFunnelAdapter]. The listener replaces any earlier one, so the app (not the
 * library) owns composition. The mapping is closed-set: unknown reasons go to [RatingReason.OTHER], never through as text.
 */
sealed interface RatingFunnelEvent {
    data object Eligible : RatingFunnelEvent
    data class Blocked(val reason: RatingReason) : RatingFunnelEvent
    data object AskAttempted : RatingFunnelEvent
    data object FlowRequestFailed : RatingFunnelEvent
    data class FlowResult(val likelyShown: Boolean) : RatingFunnelEvent
}

class RatingFunnelAdapter(
    private val funnel: Funnel,
    private val clock: () -> Long,
    private val zone: ZoneId
) {
    private val blockedToday = HashMap<RatingReason, LocalDate>()

    fun onEvent(event: RatingFunnelEvent) {
        when (event) {
            RatingFunnelEvent.Eligible -> funnel.step(Step.RATING_ELIGIBLE)
            // The library reports a block after every finished transcription; one per reason per day is plenty.
            is RatingFunnelEvent.Blocked -> {
                val today = Instant.ofEpochMilli(clock()).atZone(zone).toLocalDate()
                if (blockedToday[event.reason] != today) {
                    blockedToday[event.reason] = today
                    funnel.step(Step.RATING_BLOCKED, event.reason)
                }
            }
            RatingFunnelEvent.AskAttempted -> funnel.step(Step.RATING_ASK)
            RatingFunnelEvent.FlowRequestFailed -> funnel.step(Step.RATING_FLOW_FAILED)
            is RatingFunnelEvent.FlowResult ->
                funnel.step(Step.RATING_FLOW_RESULT, if (event.likelyShown) RatingShown.SHOWN else RatingShown.NOT_SHOWN)
        }
    }
}

/** The library event in the ledger's closed set; null for events the ledger does not count (a recorded moment). */
fun RatingEvent.toFunnelEvent(): RatingFunnelEvent? = when (this) {
    is RatingEvent.MomentRecorded -> null
    is RatingEvent.Eligible -> RatingFunnelEvent.Eligible
    is RatingEvent.Blocked -> RatingFunnelEvent.Blocked(
        when (reason) {
            RatingEvent.BlockReason.TOO_EARLY -> RatingReason.TOO_EARLY
            RatingEvent.BlockReason.NOT_ENOUGH_MOMENTS -> RatingReason.TOO_FEW_MOMENTS
            RatingEvent.BlockReason.MAX_ATTEMPTS -> RatingReason.ASK_LIMIT
            RatingEvent.BlockReason.COOLDOWN, RatingEvent.BlockReason.RETRY_LATER -> RatingReason.TOO_SOON_AFTER_ASK
            RatingEvent.BlockReason.RECENT_ERROR -> RatingReason.RECENT_ERROR
            else -> RatingReason.OTHER
        }
    )
    is RatingEvent.AskAttempted -> RatingFunnelEvent.AskAttempted
    is RatingEvent.FlowRequestFailed -> RatingFunnelEvent.FlowRequestFailed
    is RatingEvent.FlowResult -> RatingFunnelEvent.FlowResult(likelyShown)
}
