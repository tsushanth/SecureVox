package com.securevox.app.update

/**
 * Process-wide "the user is busy" flags, read by the in-app update prompt so it never appears on top of
 * a recording, playback or the setup screen. Written by the recorder, the player and the nav host; read from the main thread.
 */
object ActiveWork {
    @Volatile var recording: Boolean = false
    @Volatile var playing: Boolean = false
    @Volatile var setupOnScreen: Boolean = false

    /**
     * True when an update prompt may appear. False while recording (paused included), while a note plays,
     * while the first-run or banner setup screen is showing, and while the app lock screen is up.
     */
    fun canInterrupt(lockScreenShowing: Boolean): Boolean =
        !recording && !playing && !setupOnScreen && !lockScreenShowing
}
