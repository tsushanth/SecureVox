package com.securevox.app.update

/**
 * Decides whether to offer the Google Play in-app update (flexible download) right now.
 * Pure function: no Android classes, so every rule is covered by a JVM test.
 */
object UpdatePromptPolicy {
    const val PLAY_INSTALLER = "com.android.vending"

    /** A new Play release must have been out this long before we offer it (null means Play did not say). */
    const val MIN_STALENESS_DAYS = 2

    /** The same update is offered at most once in this window. */
    const val REPROMPT_WINDOW_MS = 7L * 24 * 60 * 60 * 1000

    /** Updates with Play priority at or above this may use the full-screen IMMEDIATE flow, but only if [InAppUpdater.ALLOW_IMMEDIATE] is on. */
    const val IMMEDIATE_PRIORITY = 4

    /**
     * @param installerIsPlay the app was installed by Google Play (in-app updates only work then)
     * @param updateAvailable Play reports a newer version
     * @param flexibleAllowed Play allows the update type we want to start
     * @param stalenessDays days since the update reached this device's Play, or null when unknown
     * @param versionCode version code of the available update
     * @param lastPromptedVersion version code we last offered (0 when never)
     * @param lastPromptedAtMillis when we last offered it (0 when never)
     * @param canInterrupt false while a prompt would hurt (recording, playback, setup, locked)
     */
    fun shouldPrompt(
        installerIsPlay: Boolean,
        updateAvailable: Boolean,
        flexibleAllowed: Boolean,
        stalenessDays: Int?,
        versionCode: Int,
        lastPromptedVersion: Int,
        lastPromptedAtMillis: Long,
        nowMillis: Long,
        canInterrupt: Boolean = true,
    ): Boolean {
        if (!installerIsPlay) return false
        if (!updateAvailable || !flexibleAllowed) return false
        if (stalenessDays != null && stalenessDays < MIN_STALENESS_DAYS) return false
        if (lastPromptedVersion == versionCode && nowMillis - lastPromptedAtMillis < REPROMPT_WINDOW_MS) return false
        return canInterrupt
    }
}
