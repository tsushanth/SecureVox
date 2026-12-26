package com.securevox.app.notify

import android.content.Context
import android.content.Intent
import com.securevox.app.feedback.RatingCounters
import com.securevox.app.util.funnel.Buckets
import com.securevox.app.util.funnel.SettingWhich
import com.securevox.app.util.funnel.Step
import com.securevox.app.util.funnel.funnel
import com.kreativekoala.usersignal.LifecycleEvent

/**
 * "Transcript ready" notice: the in-app off switch and its id-free counters (app_lifecycle.prompt_counters, family pulse, the
 * same path as the review card counters). Counter triggers: notif_shown_transcript_ready, notif_opened_transcript_ready,
 * notif_perm_granted_first_transcript / notif_perm_denied_first_transcript (the system prompt), notif_perm_denied_rationale
 * ("Not now" on the explanation), notif_setting_on / notif_setting_off. Names only: no titles, no transcript, no recording data.
 */
object NotifyCounters {
    const val KIND = "transcript_ready"
    /** Put on the notice's tap intent, so a tap is told apart from other ways of opening a recording. */
    const val EXTRA_NOTIF_KIND = "com.securevox.app.NOTIF_KIND"
    private const val PREFS = "notify_settings"
    private const val KEY_READY_ON = "transcript_ready_on"

    fun readyEnabled(c: Context): Boolean = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_READY_ON, true)

    fun setReadyEnabled(c: Context, on: Boolean) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_READY_ON, on).apply()
        RatingCounters.count(settingTrigger(on), LifecycleEvent.ANSWERED)
        runCatching { funnel().step(Step.SETTING_CHANGED, SettingWhich.TRANSCRIPT_READY_NOTICE, Buckets.toggle(on)) }
    }

    fun shown() = RatingCounters.count("notif_shown_$KIND", LifecycleEvent.SHOWN)

    /** MainActivity: a launch from the notice counts notif_opened once. */
    fun onLaunchIntent(intent: Intent?) {
        val kind = intent?.getStringExtra(EXTRA_NOTIF_KIND) ?: return
        intent.removeExtra(EXTRA_NOTIF_KIND)
        if (kind == KIND) RatingCounters.count("notif_opened_$KIND", LifecycleEvent.ANSWERED)
    }

    /** The system prompt's answer (asked once, at the first queued transcription). */
    fun permissionFromDialog(granted: Boolean) = RatingCounters.count(permissionTrigger(granted, "first_transcript"), LifecycleEvent.ANSWERED)

    /** "Not now" (or dismiss) on the explanation shown before the system prompt. */
    fun permissionNotNow() = RatingCounters.count(permissionTrigger(false, "rationale"), LifecycleEvent.ANSWERED)

    // Pure, unit tested (the server takes triggers matching ^[A-Za-z0-9][A-Za-z0-9_.-]{0,47}$, ".robot" may be appended).
    fun permissionTrigger(granted: Boolean, source: String) = "notif_perm_" + (if (granted) "granted" else "denied") + "_" + source
    fun settingTrigger(on: Boolean) = "notif_setting_" + if (on) "on" else "off"
}
