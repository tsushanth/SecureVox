package com.securevox.app.speed

/** What the user should be told about WHEN a queued note will start, so the estimate is not promised for a start that is deferred. */
enum class StartExpectation { IMMEDIATE, WAITS_FOR_CHARGER, WAITS_FOR_BATTERY, WAITS_FOR_STORAGE, WAITS_FOR_SAVER_OFF, QUEUED_BEHIND }

object StartExpectations {
    /**
     * A note that starts right now is started from the screen the user is looking at, so it can run as a foreground service for
     * as long as it takes and "about N min" is honest. A note whose start is deferred (waiting for the charger, battery, storage,
     * battery saver, or for the notes ahead of it) begins later in the background, where Android may refuse the foreground
     * service and run it in slices of about ten minutes, so it gets the reason instead of an estimate.
     */
    fun of(mode: TranscriptionMode, conditions: JobMachine.Conditions, queuedBehindOthers: Boolean): StartExpectation {
        if (mode == TranscriptionMode.INSTANT) return StartExpectation.IMMEDIATE
        return when (JobMachine.pauseReason(conditions)) {
            PauseReason.NOT_CHARGING -> StartExpectation.WAITS_FOR_CHARGER
            PauseReason.STORAGE_LOW -> StartExpectation.WAITS_FOR_STORAGE
            PauseReason.LOW_BATTERY -> StartExpectation.WAITS_FOR_BATTERY
            PauseReason.POWER_SAVER -> StartExpectation.WAITS_FOR_SAVER_OFF
            else -> if (queuedBehindOthers) StartExpectation.QUEUED_BEHIND else StartExpectation.IMMEDIATE
        }
    }
}
