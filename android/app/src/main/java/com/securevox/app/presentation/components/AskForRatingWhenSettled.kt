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
 * About 1.5 s after this screen is in front of the user and [ready], asks for a Play review if a finished transcription
 * is waiting (RatingKit.recordSuccess in TranscriptionWorker) and the policy agrees. [successes] restarts the wait when
 * one finishes while the screen is up. Does nothing when nothing is waiting, so it is never a launch prompt.
 * [whatsNew]: also offer the "Update available / What's new" card at the same quiet moment (main list only).
 */
@Composable
fun AskForRatingWhenSettled(successes: Int, ready: Boolean, whatsNew: Boolean = false) {
    val activity = LocalContext.current.findComponentActivity() ?: return
    if (!ready) return
    LaunchedEffect(activity, successes) {
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(RATING_ASK_DELAY_MS)
            RatingKit.askIfPending(activity)
            if (whatsNew) com.kreativekoala.whatsnew.WhatsNew.maybeShow(activity)
        }
    }
}

private tailrec fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}
