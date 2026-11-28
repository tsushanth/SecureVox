package com.securevox.app.speed

import androidx.work.WorkInfo

/** Maps WorkManager's reason for stopping a running job to what the job should record. */
object StopReasons {

    /**
     * The pause reason for a stop, or null when the app itself cancelled the work (nothing to resume: a cancel or a
     * delete). The Android 15 foreground-service time limit is its own case: the job continues once the system allows it
     * (opening the app resets the limit).
     */
    fun pauseFor(stopReason: Int): PauseReason? = when (stopReason) {
        WorkInfo.STOP_REASON_CANCELLED_BY_APP -> null
        WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW -> PauseReason.LOW_BATTERY
        WorkInfo.STOP_REASON_CONSTRAINT_CHARGING -> PauseReason.NOT_CHARGING
        WorkInfo.STOP_REASON_CONSTRAINT_STORAGE_NOT_LOW -> PauseReason.STORAGE_LOW
        WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT -> PauseReason.FGS_TIMEOUT
        else -> PauseReason.SYSTEM_STOP
    }
}
