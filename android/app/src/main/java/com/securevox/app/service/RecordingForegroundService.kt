package com.securevox.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.securevox.app.MainActivity
import com.securevox.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Keeps a recording alive while SecureVox is in the background or the screen is locked. Android silences the microphone
 * of a backgrounded app and may kill its process; a foreground service of type microphone, started while the app is on
 * screen, is what allows capture to continue.
 *
 * The recorder itself stays where it was (RecordingsViewModel owns [AudioRecorderService]); this service only holds the
 * process and shows the "Recording" notification with a Stop button. It starts and ends with [RecordingSession], and
 * does not restart itself: a recording cannot be resumed after the process dies, and Android 14 refuses to start a
 * microphone service from the background anyway. Whatever was written before a kill is kept and repaired on the next
 * launch by [com.securevox.app.data.RecordingRecovery].
 *
 * The notification shows no recording title (it can appear on the lock screen). If the user has turned notifications
 * off, the service still runs and recording still works; Android just lists it in its foreground-apps drawer instead.
 */
class RecordingForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForegroundService() requires startForeground() within seconds, even if we are about to stop again.
        val promoted = enterForeground()
        val next = if (intent?.action == ACTION_STOP) {
            // Ask the recorder's owner to stop the normal way (saves the row, starts transcription).
            RecordingServicePolicy.afterStopRequest(RecordingSession.requestStop())
        } else {
            RecordingServicePolicy.afterStart(promoted, RecordingSession.isActive)
        }
        if (next == RecordingServicePolicy.Next.STOP) {
            leave()
            return START_NOT_STICKY
        }
        if (watcher == null) {
            watcher = scope.launch {
                RecordingSession.active.first { !it }
                leave()
            }
        }
        return START_NOT_STICKY
    }

    private fun enterForeground(): Boolean = try {
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, buildNotification(this),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        )
        true
    } catch (e: Exception) {
        // Recording itself carries on in the foreground; only the background protection is missing.
        Log.w(TAG, "Could not start the microphone foreground service", e)
        false
    }

    private fun leave() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RecordingFgService"
        const val ACTION_STOP = "com.securevox.app.action.STOP_RECORDING"
        const val CHANNEL_ID = "recording"
        const val NOTIFICATION_ID = 9103

        /** Call from the screen the user tapped Record on, while the app is visible (Android 14 refuses it from the background). */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, RecordingForegroundService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "Could not start the recording service", e)
            }
        }

        private fun ensureChannel(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.recording_label), NotificationManager.IMPORTANCE_LOW)
            )
        }

        private fun buildNotification(context: Context): Notification {
            ensureChannel(context)
            val open = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val stop = PendingIntent.getService(
                context, 1,
                Intent(context, RecordingForegroundService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle(context.getString(R.string.recording_label))
                .setContentText(context.getString(R.string.app_name))
                .setSmallIcon(R.drawable.ic_tile_mic)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentIntent(open)
                .addAction(0, context.getString(R.string.stop_recording), stop)
                .build()
        }
    }
}
