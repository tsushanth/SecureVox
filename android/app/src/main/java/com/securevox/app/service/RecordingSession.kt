package com.securevox.app.service

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether a recording is in progress, shared between the recording screen's view model (which owns the recorder) and
 * [RecordingForegroundService] (which keeps the process and the microphone alive while the app is in the background).
 * It holds no audio and no recording details: only "a recording is on" and a stop request from the notification.
 */
object RecordingSession {
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()
    val isActive: Boolean get() = _active.value

    private val _stopRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** The notification's Stop button. The view model collects this and stops the recording the normal way. */
    val stopRequests: SharedFlow<Unit> = _stopRequests.asSharedFlow()

    /** A recording is about to start. */
    fun begin() {
        _active.value = true
    }

    /** The recording ended or never started. */
    fun end() {
        _active.value = false
    }

    /** True when the recorder's owner is listening and will stop; false means nobody can act on it. */
    fun requestStop(): Boolean = _stopRequests.subscriptionCount.value > 0 && _stopRequests.tryEmit(Unit)
}

/** What the foreground service does with each start command. Kept separate from Android so it can be tested on the JVM. */
object RecordingServicePolicy {
    enum class Next {
        /** Keep running as the foreground service until the session ends. */
        STAY,
        /** Nothing to keep alive: leave the foreground and stop. */
        STOP
    }

    /**
     * [promoted]: the service managed to become a foreground service (it can fail, for example when the system refuses a
     * microphone service). [sessionActive]: a recording is on. A service the system restarts after killing the process finds
     * no session and ends at once, rather than holding a notification and the microphone for nothing.
     */
    fun afterStart(promoted: Boolean, sessionActive: Boolean): Next =
        if (promoted && sessionActive) Next.STAY else Next.STOP

    /** The Stop button: stay only while the recorder's owner heard the request and is finishing the recording. */
    fun afterStopRequest(heard: Boolean): Next = if (heard) Next.STAY else Next.STOP
}
