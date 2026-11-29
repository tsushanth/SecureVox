package com.securevox.app.speed

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import com.securevox.app.presentation.settings.dataStore
import com.securevox.app.whisper.LiveTranscriber
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The ONE speed-related setting the user sees: "Show live captions while recording". Internally it is the old three-way choice,
 * unchanged on disk and in every decision:
 *
 *   [ModeChoice.INSTANT]    = captions ON,  notes keep transcribing on low battery (the app's long-standing behaviour)
 *   [ModeChoice.BACKGROUND] = captions OFF, notes pause on low battery / battery saver unless charging, and queue in order
 *   [ModeChoice.AUTO]       = follows the speed test: ON when this phone keeps up, OFF when it does not (no result yet: ON)
 *
 * Nothing about the speed test, its thresholds, the defaults, the engine or the switch-when-it-cannot-keep-up rule changes.
 */
object LiveCaptionsSetting {

    /** What the switch shows: the value the app will actually use. Captions are on unless the choice or a measured slow phone says off. */
    fun effectiveOn(choice: ModeChoice, measuredRtf: Double?, isLowRamDevice: Boolean): Boolean =
        LiveCaptionPolicy.allowed(choice, measuredRtf, isLowRamDevice, modelHeld = false)

    /**
     * The one plain line "We turned live captions off because this phone cannot keep up": only when the setting is Automatic, a speed
     * test result exists (and no test is running over it), and that result switched captions off. Never for a user's own choice.
     */
    fun slowPhoneNoteVisible(choice: ModeChoice, hasResult: Boolean, testRunning: Boolean, measuredRtf: Double?, isLowRamDevice: Boolean): Boolean =
        choice == ModeChoice.AUTO && hasResult && !testRunning && !effectiveOn(choice, measuredRtf, isLowRamDevice)

    /** What a tap on the switch saves: the user's own answer, which then wins over the speed test. */
    fun choiceFor(switchOn: Boolean): ModeChoice = if (switchOn) ModeChoice.INSTANT else ModeChoice.BACKGROUND

    /**
     * Carries an earlier install's settings into the one switch. Two earlier settings existed: the three-way speed choice and the
     * plain "Live captions" switch (on unless turned off). Captions the user had switched off stay off whatever the speed choice was;
     * otherwise the saved speed choice maps exactly (Instant to on, Background to off, Automatic or none to Automatic).
     */
    fun migrate(savedChoiceCode: String?, earlierCaptionsSwitch: Boolean?): ModeChoice =
        if (earlierCaptionsSwitch == false) ModeChoice.BACKGROUND else ModeChoice.fromCode(savedChoiceCode)

    /** Applies [migrate] once per install of the preferences file (a restored phone starts again: the speed files are not backed up). */
    fun applyMigration(context: Context, earlierCaptionsSwitch: Boolean?) {
        if (SpeedPrefs.captionsMigrated(context)) return
        SpeedPrefs.setChoice(context, migrate(SpeedPrefs.savedChoiceCode(context), earlierCaptionsSwitch))
        SpeedPrefs.setCaptionsMigrated(context, true)
    }

    private val migrationLock = Mutex()

    /** Reads the earlier "Live captions" switch from the app's settings and migrates. Safe to call from anywhere, any number of times. */
    suspend fun ensureMigrated(context: Context) {
        val app = context.applicationContext
        if (SpeedPrefs.captionsMigrated(app)) return
        migrationLock.withLock {
            if (SpeedPrefs.captionsMigrated(app)) return
            val prefs: Preferences = try { app.dataStore.data.first() } catch (e: Exception) { return }
            applyMigration(app, prefs[LiveTranscriber.KEY_ENABLED])
        }
    }
}
