package com.securevox.app.feedback

import android.content.Context
import android.os.Build
import com.securevox.app.BuildConfig
import com.kreativekoala.ratingkit.RatingEvent
import com.kreativekoala.usersignal.CounterEvent
import com.kreativekoala.usersignal.FormFamily
import com.kreativekoala.usersignal.LifecycleEvent
import com.kreativekoala.usersignal.Payload
import com.kreativekoala.usersignal.Transports
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

/**
 * Play review card and "Enjoying SecureVox?" events as id-free daily counters, so we can see whether the card is ever
 * reached. Same server and key as [ExitFeedback] (Supabase app_lifecycle.prompt_counters, app "securevox"): each event adds 1
 * to a (day, family, trigger, event) row. No install id, no version, no text. Debug builds send nothing; store robots, emulators and non-Play installs send with the trigger tagged ".robot".
 *
 * Fire and forget: a counter that cannot be sent (offline) is lost. These are rare events and the counts are a floor.
 */
object RatingCounters {
    /** (trigger, event) for a RatingKit event, or null when it is not counted. Triggers sit under family "pulse". */
    fun forRating(event: RatingEvent): Pair<String, LifecycleEvent>? = when (event) {
        is RatingEvent.AskAttempted -> "rating_ask" to LifecycleEvent.SHOWN
        is RatingEvent.FlowResult -> "rating_card" to if (event.likelyShown) LifecycleEvent.SHOWN else LifecycleEvent.IGNORED
        is RatingEvent.FlowRequestFailed -> "rating_request_failed" to LifecycleEvent.SHOWN
        is RatingEvent.MomentRecorded, is RatingEvent.Eligible, is RatingEvent.Blocked -> null
    }

    /** (trigger, event) for a RatingKit-Android :enjoy event, or null when it is not counted. [params] carries `step` for enjoy_abandoned. */
    fun forEnjoy(name: String, params: Map<String, String> = emptyMap()): Pair<String, LifecycleEvent>? = when (name) {
        "enjoy_prompt_shown" -> "enjoy" to LifecycleEvent.SHOWN
        "enjoy_yes" -> "enjoy_yes" to LifecycleEvent.ANSWERED
        "enjoy_no" -> "enjoy_no" to LifecycleEvent.ANSWERED
        "enjoy_dismissed" -> "enjoy" to LifecycleEvent.DISMISSED
        "enjoy_skip" -> "enjoy_feedback" to LifecycleEvent.DISMISSED
        "enjoy_feedback_sent" -> "enjoy_feedback_sent" to LifecycleEvent.ANSWERED
        "enjoy_email_opened" -> "enjoy_email_opened" to LifecycleEvent.ANSWERED
        "enjoy_abandoned" -> (if (params["step"] == "feedback") "enjoy_feedback" else "enjoy") to LifecycleEvent.IGNORED
        else -> null
    }

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "rating-counters").apply { isDaemon = true } }
    @Volatile private var enabled = false
    /** Why this install looks like a store robot or a non-Play install (RobotDevice), or null. Robots are tagged, not dropped. */
    @Volatile private var robot: String? = null

    /**
     * Call once from Application.onCreate, after RatingKit.init and Enjoy.init. Sets the Enjoy listener only: SecureVox's
     * single RatingKit listener also feeds the on-phone ledger (RatingSeam), so it calls [onRating] itself.
     */
    fun init(context: Context) {
        // Owner 2026-12-24: SecureVox sends these id-free counts again (reverses the 12-23 local-only setting). Store robots,
        // emulators and non-Play installs are tagged ".robot" on the trigger, not dropped.
        robot = com.kreativekoala.ratingkit.RobotDevice.reason(context)
        enabled = !BuildConfig.DEBUG && Build.VERSION.SDK_INT >= 26 && BuildConfig.EXIT_FEEDBACK_KEY.isNotBlank()
        com.kreativekoala.enjoy.Enjoy.setEventListener { name, params -> forEnjoy(name, params)?.let { send(it) } }
    }

    /** Counts a RatingKit event (no-op for events that are not counted). Never throws. */
    fun onRating(event: RatingEvent) {
        try { forRating(event)?.let { send(it) } } catch (_: Throwable) {}
    }

    /** Other id-free counters on the same path (notification events, see notify/NotifyCounters). Never throws. */
    fun count(trigger: String, event: LifecycleEvent) {
        try { send(trigger to event) } catch (_: Throwable) {}
    }

    private fun send(counter: Pair<String, LifecycleEvent>) {
        if (!enabled) return
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
        val payload = Payload.CounterPayload(CounterEvent(ExitFeedback.APP_ID, day, FormFamily.PULSE, com.kreativekoala.ratingkit.RobotDevice.tagTrigger(counter.first, robot), counter.second))
        try {
            io.execute {
                try { Transports.create(ExitFeedback.BASE_URL, BuildConfig.EXIT_FEEDBACK_KEY).send(payload) } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {
        }
    }
}
