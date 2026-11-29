package com.securevox.app.speed

import android.content.Context

/**
 * The speed settings, in the same preferences file as the rest of the app's simple flags. Read synchronously from workers.
 * Defaults: mode Automatic, not only while charging, retries OFF for background notes, 15 s chunks OFF (their accuracy
 * is not measured yet).
 */
/**
 * The preference files that describe THIS phone: speed test results, the dot-product crash guard, and the user's speed choices.
 * They are excluded from Android's cloud backup and device transfer (res/xml/backup_rules.xml and data_extraction_rules.xml),
 * so a restore onto a new phone starts from a clean slate instead of carrying a dismissed card, "Not now" answers, a crash
 * strike or another phone's speed over. NativeLoader and the stores below must use these names.
 */
object SpeedFiles {
    const val SPEED = "securevox_speed"
    const val PROBE = "securevox_probe"
}

object SpeedPrefs {
    private const val PREFS = SpeedFiles.SPEED
    private const val KEY_CHOICE = "speed_mode_choice"
    private const val KEY_ONLY_CHARGING = "speed_only_while_charging"
    private const val KEY_SKIP_RETRIES = "speed_background_skip_retries"
    private const val KEY_SHORT_CHUNKS = "speed_short_chunks"
    private const val KEY_CARD_DISMISSED = "speed_card_dismissed"
    private const val KEY_CAPTIONS_MIGRATED = "live_captions_setting_migrated"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun choice(c: Context): ModeChoice = ModeChoice.fromCode(prefs(c).getString(KEY_CHOICE, null))
    fun setChoice(c: Context, v: ModeChoice) = prefs(c).edit().putString(KEY_CHOICE, v.code).apply()

    /** The saved choice exactly as stored (null when never saved), for the one-time carry-over to the single captions switch. */
    fun savedChoiceCode(c: Context): String? = prefs(c).getString(KEY_CHOICE, null)

    /** Whether the earlier two settings have been folded into the one captions switch ([LiveCaptionsSetting.migrate]). */
    fun captionsMigrated(c: Context): Boolean = prefs(c).getBoolean(KEY_CAPTIONS_MIGRATED, false)
    fun setCaptionsMigrated(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_CAPTIONS_MIGRATED, v).apply()

    fun onlyWhileCharging(c: Context): Boolean = prefs(c).getBoolean(KEY_ONLY_CHARGING, false)
    fun setOnlyWhileCharging(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_ONLY_CHARGING, v).apply()

    /**
     * Whether background notes skip the decoder's retries at a higher temperature. Default false: retries stay ON. Measured
     * (tools/lang-bench/background-decoding-results.md): with them off the Hindi models drop or loop words on long audio
     * (WER 71 against 53 for the compact Hindi tiny model, loops 4 against 1), English is unchanged. Skipping them is a
     * speed choice the user makes, not a default.
     */
    fun backgroundSkipRetries(c: Context): Boolean = prefs(c).getBoolean(KEY_SKIP_RETRIES, false)
    fun setBackgroundSkipRetries(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_SKIP_RETRIES, v).apply()

    fun shortChunks(c: Context): Boolean = prefs(c).getBoolean(KEY_SHORT_CHUNKS, false)
    fun setShortChunks(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_SHORT_CHUNKS, v).apply()

    fun cardDismissed(c: Context): Boolean = prefs(c).getBoolean(KEY_CARD_DISMISSED, false)
    fun setCardDismissed(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_CARD_DISMISSED, v).apply()

    /** Decode settings for a job of [mode]: Instant keeps the app's long-standing behaviour, Background follows Settings. */
    fun decodeFor(c: Context, mode: TranscriptionMode): DecodeSettings = when (mode) {
        TranscriptionMode.INSTANT -> DecodeSettings.INSTANT
        TranscriptionMode.BACKGROUND -> DecodeSettings(retriesOff = backgroundSkipRetries(c), shortChunks = shortChunks(c))
    }
}

/** Probe results on this phone, one entry per [ProbeKey]. Pure encode/decode so it is unit tested. */
object ProbeRecordCodec {
    fun encode(r: ProbeRecord): String = listOf(
        r.rtf?.toString() ?: "", if (r.timedOut) "1" else "0", r.rtfAtLeast?.toString() ?: "",
        r.measuredAtMs, r.availBytesAtProbe, r.thermalAtProbe, r.clipAudioMs, r.processingMs,
        r.encodeMsPerWindow, r.decodeMs, r.tokens
    ).joinToString(";")

    fun decode(s: String?): ProbeRecord? {
        val p = s?.split(";") ?: return null
        if (p.size != 11) return null
        return try {
            ProbeRecord(
                rtf = p[0].takeIf { it.isNotEmpty() }?.toDouble(),
                timedOut = p[1] == "1",
                rtfAtLeast = p[2].takeIf { it.isNotEmpty() }?.toDouble(),
                measuredAtMs = p[3].toLong(), availBytesAtProbe = p[4].toLong(), thermalAtProbe = p[5].toInt(),
                clipAudioMs = p[6].toLong(), processingMs = p[7].toLong(),
                encodeMsPerWindow = p[8].toDouble(), decodeMs = p[9].toDouble(), tokens = p[10].toInt()
            ).takeIf { it.effectiveRtf?.let { v -> v > 0 && v.isFinite() } == true }
        } catch (e: NumberFormatException) { null }
    }
}

object SpeedProbeStore {
    private const val PREFS = SpeedFiles.PROBE
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(c: Context, key: ProbeKey): ProbeRecord? = ProbeRecordCodec.decode(prefs(c).getString(key.id(), null))
    fun put(c: Context, key: ProbeKey, r: ProbeRecord) = prefs(c).edit().putString(key.id(), ProbeRecordCodec.encode(r)).apply()
    fun clear(c: Context) = prefs(c).edit().clear().apply()
}
