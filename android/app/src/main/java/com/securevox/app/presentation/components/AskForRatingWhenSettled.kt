package com.securevox.app.presentation.components

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.kreativekoala.ratingkit.RatingKit
import kotlinx.coroutines.delay

private const val RATING_ASK_DELAY_MS = 1_500L


/**
 * Review-card thresholds. One transcription that produced text, on any day, instead of the library default of 2 successes
 * and 2 days: "Enjoying SecureVox?" needs 3 successes on 3 days or 5 in total, so with the default the question could be
 * due on day 0-1 while the card still waited for day 2 (rating audit 2026-12-22; owner rule: the card always comes first).
 * Gaps (60, then 120 days), 3 lifetime asks and the 2 hour quiet period after a failure stay the library defaults.
 */
object RatingAsk {
    val CONFIG = com.kreativekoala.ratingkit.RatingPolicy.Config(minMoments = 1, minDaysSinceFirstOpen = 0)
}

/**
 * About 1.5 s after this screen is in front of the user and [ready], asks for a Play review if a finished transcription
 * is waiting (RatingKit.recordSuccess in TranscriptionWorker) and the policy agrees. [successes] restarts the wait when
 * one finishes while the screen is up. Does nothing when nothing is waiting, so it is never a launch prompt.
 */
@Composable
fun AskForRatingWhenSettled(successes: Int, ready: Boolean) {
    val activity = LocalContext.current.findComponentActivity() ?: return
    if (!ready) return
    LaunchedEffect(activity, successes) {
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(RATING_ASK_DELAY_MS)
            RatingKit.askIfPending(activity)
        }
    }
}

private tailrec fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}
