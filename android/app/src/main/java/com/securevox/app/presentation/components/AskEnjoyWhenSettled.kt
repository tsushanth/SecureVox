package com.securevox.app.presentation.components

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.kreativekoala.enjoy.Enjoy
import kotlinx.coroutines.delay

/**
 * "Enjoying SecureVox?" (RatingKit-Android :enjoy) is offered only after a real success: a transcription that produced
 * text finished in this app session (the same rule the library applies). The library owns the rest of eligibility, with no
 * app-side override: from the first success, at most once per session, 14 days after Yes, 3 after No, next session after a
 * dismissal, never in a session where the Play review card was requested or another prompt showed. It never decides whether
 * the review card shows.
 */
object EnjoyMoment {
    const val PLACEMENT_LIST = "recordings_list"
    const val PLACEMENT_TRANSCRIPT = "transcript"

    /** Runs after [RATING_ASK_DELAY_MS][AskForRatingWhenSettled] so the review ask always has its turn first. */
    const val DELAY_MS = 2_500L

    @Volatile
    var finishedThisSession: Boolean = false
        private set

    /** Called where the rating moment is counted (TranscriptionWorker, text produced). Any thread. */
    fun onTranscriptionFinished(context: Context) {
        markFinished()
        Enjoy.recordSuccess(context.applicationContext, "transcription_done")
    }

    internal fun markFinished() { finishedThisSession = true }

    internal fun resetForTest() { finishedThisSession = false }

    /** The screen is calm ([ready]) and a transcription finished in this session. */
    fun shouldOffer(ready: Boolean, finishedThisSession: Boolean = this.finishedThisSession): Boolean =
        ready && finishedThisSession
}

/**
 * About 2.5 s after this screen is in front of the user and [ready] (1 s after [AskForRatingWhenSettled]), offers
 * "Enjoying SecureVox?" at [placement] if [EnjoyMoment.shouldOffer] agrees. [successes] restarts the wait when a
 * transcription finishes while the screen is up.
 */
@Composable
fun AskEnjoyWhenSettled(successes: Int, ready: Boolean, placement: String) {
    val activity = LocalContext.current.findActivityForEnjoy() ?: return
    if (!ready) return
    LaunchedEffect(activity, successes) {
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(EnjoyMoment.DELAY_MS)
            if (EnjoyMoment.shouldOffer(ready = true)) Enjoy.maybeShow(activity, placement)
        }
    }
}

private tailrec fun Context.findActivityForEnjoy(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findActivityForEnjoy()
    else -> null
}
