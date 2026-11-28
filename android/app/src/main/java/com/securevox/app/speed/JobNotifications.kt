package com.securevox.app.speed

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.securevox.app.IncomingActions
import com.securevox.app.MainActivity
import com.securevox.app.R
import com.securevox.app.notify.NotificationPermission
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The ongoing notification of a transcription job (also the foreground service's notification) and the "paused" notice.
 * Titles say nothing about the recording: a title can be private and notifications show on the lock screen.
 */
object JobNotifications {
    const val CHANNEL_ID = "transcription"
    const val ONGOING_ID = 9101
    const val PAUSED_ID = 9102
    const val ACTION_CANCEL = "com.securevox.app.action.CANCEL_TRANSCRIPTION"

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID, context.getString(R.string.notif_channel_progress_name), NotificationManager.IMPORTANCE_LOW
        ).apply { description = context.getString(R.string.notif_channel_progress_description) }
        manager.createNotificationChannel(channel)
    }

    private fun openIntent(context: Context, recordingId: String): PendingIntent {
        val open = Intent(context, MainActivity::class.java)
            .setAction(IncomingActions.ACTION_OPEN_RECORDING)
            .putExtra(IncomingActions.EXTRA_RECORDING_ID, recordingId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, 30_000 + (recordingId.hashCode() and 0xFFF), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun cancelIntent(context: Context, recordingId: String): PendingIntent {
        val intent = Intent(context, JobControlReceiver::class.java).setAction(ACTION_CANCEL).putExtra(IncomingActions.EXTRA_RECORDING_ID, recordingId)
        return PendingIntent.getBroadcast(context, 31_000 + (recordingId.hashCode() and 0xFFF), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** The progress notification. [etaMinutes] null shows percent only; [note] is a one-line explanation (for example the mode switch). */
    fun progress(
        context: Context, recordingId: String, mode: TranscriptionMode, progress: Int, etaMinutes: Int?, note: String? = null
    ): Notification {
        ensureChannel(context)
        val background = mode == TranscriptionMode.BACKGROUND
        val text = when {
            background && etaMinutes != null -> context.getString(R.string.notif_bg_text, progress, etaMinutes)
            background -> context.getString(R.string.notif_bg_text_nominutes, progress)
            else -> context.getString(R.string.notif_progress_text, progress)
        }
        val b = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(context.getString(if (background) R.string.notif_bg_title else R.string.notif_progress_title))
            .setContentText(text)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setProgress(100, progress, false)
            .setContentIntent(openIntent(context, recordingId))
            .addAction(0, context.getString(R.string.notif_bg_cancel), cancelIntent(context, recordingId))
        if (note != null) b.setStyle(NotificationCompat.BigTextStyle().bigText("$text\n$note")).setSubText(note)
        return b.build()
    }

    private fun pausedText(context: Context, reason: PauseReason): String? = when (reason) {
        PauseReason.NOT_CHARGING -> context.getString(R.string.notif_bg_paused_charging)
        PauseReason.LOW_BATTERY -> context.getString(R.string.notif_bg_paused_battery)
        PauseReason.POWER_SAVER -> context.getString(R.string.notif_bg_paused_saver)
        PauseReason.STORAGE_LOW -> context.getString(R.string.notif_bg_paused_storage)
        PauseReason.FGS_TIMEOUT, PauseReason.SYSTEM_STOP -> null // the system's own limit: it resumes by itself, nothing to explain
    }

    private fun mayPost(context: Context): Boolean {
        val manager = NotificationManagerCompat.from(context)
        return manager.areNotificationsEnabled() && (
            Build.VERSION.SDK_INT < NotificationPermission.FIRST_SDK_WITH_PERMISSION ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            )
    }

    /** A plain (not ongoing) notice saying why the job waits. Does nothing when notifications are off. */
    fun postPaused(context: Context, recordingId: String, reason: PauseReason, progress: Int) {
        val app = context.applicationContext
        val text = pausedText(app, reason) ?: return
        if (!mayPost(app)) return
        ensureChannel(app)
        val n = NotificationCompat.Builder(app, CHANNEL_ID)
            .setContentTitle(app.getString(R.string.notif_bg_title))
            .setContentText("$text ($progress%)")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(openIntent(app, recordingId))
            .addAction(0, app.getString(R.string.notif_bg_cancel), cancelIntent(app, recordingId))
            .build()
        try { NotificationManagerCompat.from(app).notify(PAUSED_ID, n) } catch (_: SecurityException) { }
    }

    fun clearPaused(context: Context) {
        NotificationManagerCompat.from(context.applicationContext).cancel(PAUSED_ID)
    }
}

/** Receives the Cancel button of the job notifications. Not exported: only this app's own PendingIntent reaches it. */
class JobControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != JobNotifications.ACTION_CANCEL) return
        val id = intent.getStringExtra(IncomingActions.EXTRA_RECORDING_ID) ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                JobControl.cancel(context, id)
                JobNotifications.clearPaused(context)
            } finally {
                pending.finish()
            }
        }
    }
}
