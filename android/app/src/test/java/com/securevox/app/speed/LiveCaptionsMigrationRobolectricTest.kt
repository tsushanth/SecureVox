package com.securevox.app.speed

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The carry-over against real preference files: once per file, never touches the speed test results. The earlier "Live captions"
 * switch (an app DataStore value) is passed in; reading it is one line in [LiveCaptionsSetting.ensureMigrated].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LiveCaptionsMigrationRobolectricTest {
    private lateinit var context: Context

    @Before
    fun clean() {
        context = ApplicationProvider.getApplicationContext()
        reset()
    }

    /** Empties both speed files, and waits for any write a previous test left queued. */
    private fun reset() {
        for (name in listOf(SpeedFiles.SPEED, SpeedFiles.PROBE)) {
            val p = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            p.edit().clear().commit()
            p.edit().remove("live_captions_setting_migrated").remove("speed_mode_choice").commit()
        }
    }

    @Test
    fun savedInstantBackgroundAndAutoSurviveAsOnOffAndAutomatic() {
        for ((saved, want) in listOf(ModeChoice.INSTANT to ModeChoice.INSTANT, ModeChoice.BACKGROUND to ModeChoice.BACKGROUND, ModeChoice.AUTO to ModeChoice.AUTO)) {
            reset()
            SpeedPrefs.setChoice(context, saved)
            LiveCaptionsSetting.applyMigration(context, null)
            assertEquals(want, SpeedPrefs.choice(context))
            assertTrue(SpeedPrefs.captionsMigrated(context))
        }
    }

    @Test
    fun aPhoneWithNothingSavedBecomesAutomatic() {
        LiveCaptionsSetting.applyMigration(context, null)
        assertEquals(ModeChoice.AUTO, SpeedPrefs.choice(context))
    }

    @Test
    fun theEarlierSwitchTurnedOffCarriesOver() {
        LiveCaptionsSetting.applyMigration(context, false)
        assertEquals(ModeChoice.BACKGROUND, SpeedPrefs.choice(context))
    }

    @Test
    fun itRunsOnceAndNeverOverwritesALaterAnswer() {
        LiveCaptionsSetting.applyMigration(context, null)
        SpeedPrefs.setChoice(context, ModeChoice.INSTANT) // the user's own answer afterwards
        LiveCaptionsSetting.applyMigration(context, false)
        assertEquals(ModeChoice.INSTANT, SpeedPrefs.choice(context))
    }

    @Test
    fun theSpeedTestResultsAreNeverTouched() {
        val probe = context.getSharedPreferences(SpeedFiles.PROBE, Context.MODE_PRIVATE)
        probe.edit().putString("some-key", "kept").commit()
        SpeedPrefs.setChoice(context, ModeChoice.BACKGROUND)
        LiveCaptionsSetting.applyMigration(context, null)
        assertEquals("kept", probe.getString("some-key", null))
        assertEquals(setOf("some-key"), probe.all.keys)
    }

    @Test
    fun aRestoredPhoneStartsAgainFromTheBackedUpSwitchOnly() {
        // The speed files are excluded from backup, so after a restore they are empty while the app settings (DataStore) come back.
        assertFalse(SpeedPrefs.captionsMigrated(context))
        LiveCaptionsSetting.applyMigration(context, false)
        assertEquals(ModeChoice.BACKGROUND, SpeedPrefs.choice(context))
    }
}
