package com.securevox.app.speed

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.securevox.app.R
import com.securevox.app.util.funnel.Buckets
import com.securevox.app.util.funnel.SettingWhich
import com.securevox.app.util.funnel.Step
import com.securevox.app.util.funnel.funnel
import com.securevox.app.whisper.WhisperLanguage
import java.util.Locale

private const val TEN_MINUTES_MS = 10 * 60_000L

/**
 * Minutes a 10 minute note takes on this phone, from the saved speed test, or null before any test. The same arithmetic as the
 * estimate a queued note gets ([SpeedAdvisor.expectedRtf]): Hindi pays for retries when they are on, and [SpeedPolicy.etaMinutes]
 * adds its usual margin.
 */
private fun tenMinuteEta(context: android.content.Context, rtf: Double?, language: WhisperLanguage?): Int? {
    if (rtf == null) return null
    val hindi = language == WhisperLanguage.HINDI || language == WhisperLanguage.HINGLISH
    val retriesOff = SpeedPrefs.decodeFor(context, TranscriptionMode.BACKGROUND).retriesOff
    return SpeedPolicy.etaMinutes(SpeedPolicy.withRetryCost(rtf, hindi, retriesOff), TEN_MINUTES_MS)
}

@Composable
private fun skipText(skip: ProbeSkip?): String? = when (skip) {
    ProbeSkip.TOO_HOT -> stringResource(R.string.speed_test_hot)
    ProbeSkip.LOW_MEMORY -> stringResource(R.string.speed_test_memory)
    ProbeSkip.BUSY -> stringResource(R.string.speed_test_busy)
    ProbeSkip.BATTERY_SAVER -> stringResource(R.string.speed_test_saver)
    // Nothing to explain when the app was simply not on screen; anything else that stopped the test gets one honest line.
    ProbeSkip.BACKGROUNDED, null -> null
    ProbeSkip.MODEL_MISSING, ProbeSkip.NO_CLIP, ProbeSkip.FAILED -> stringResource(R.string.speed_test_failed)
}

/** The state behind the one "Show live captions while recording" switch, shared by Settings and the recordings screen. */
class LiveCaptionsUi(
    /** What the switch shows: the value the app will use. */
    val checked: Boolean,
    /** True only when Automatic switched captions off because the speed test says this phone cannot keep up. */
    val showSlowNote: Boolean,
    /** Minutes a 10 minute note takes on this phone, from the speed test (null before one). */
    val tenMinuteEta: Int?,
    /** Saves the user's own answer; it then wins over the speed test. */
    val set: (Boolean) -> Unit
)

@Composable
fun rememberLiveCaptions(): LiveCaptionsUi {
    val context = LocalContext.current
    val ui by SpeedController.state.collectAsState()
    var choice by remember { mutableStateOf(SpeedPrefs.choice(context)) }
    // The first run after an update folds the earlier two settings into this one before anything is shown or decided on.
    LaunchedEffect(Unit) {
        LiveCaptionsSetting.ensureMigrated(context)
        choice = SpeedPrefs.choice(context)
        SpeedController.refresh(context)
    }
    val rtf = ui.record?.effectiveRtf
    val lowRam = SpeedProbe.isLowRamDevice(context)
    return LiveCaptionsUi(
        checked = LiveCaptionsSetting.effectiveOn(choice, rtf, lowRam),
        showSlowNote = LiveCaptionsSetting.slowPhoneNoteVisible(choice, ui.record != null, ui.running, rtf, lowRam),
        tenMinuteEta = tenMinuteEta(context, rtf, ui.language),
        set = { on ->
            val c = LiveCaptionsSetting.choiceFor(on)
            SpeedPrefs.setChoice(context, c); choice = c
            funnel().step(Step.SETTING_CHANGED, SettingWhich.LIVE_CAPTIONS, Buckets.toggle(on))
        }
    )
}

/** "We turned live captions off because this phone cannot keep up", with how long a note takes. Shown only when [LiveCaptionsUi.showSlowNote]. */
@Composable
fun SlowPhoneNote(ui: LiveCaptionsUi, modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null) {
    Column(modifier.fillMaxWidth()) {
        Text(stringResource(R.string.speed_slow_note), style = MaterialTheme.typography.bodyMedium)
        ui.tenMinuteEta?.let {
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.speed_slow_eta, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing?.invoke()
    }
}

/**
 * On the recordings screen: measures this phone once in the background (never blocking the list) and, only when that made
 * Automatic turn live captions off, says so in one plain line with a one-tap "Turn on". Nothing is shown on a phone that keeps up.
 */
@Composable
fun LiveCaptionsNote(enabled: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var dismissed by remember { mutableStateOf(SpeedPrefs.cardDismissed(context)) }
    val captions = rememberLiveCaptions()

    // First use of this model for this language: look at what is known, and measure if nothing valid is saved. Not while
    // recording. This runs whether or not the line was dismissed: dismissing hides it, it must never stop the phone from being
    // measured again after an update, a new phone, or an expired or skipped result (cached results return at once).
    LaunchedEffect(enabled) {
        if (enabled) {
            SpeedController.refresh(context)
            SpeedController.probe(context)
        }
    }
    if (!enabled || dismissed || !captions.showSlowNote) return
    Card(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        SlowPhoneNote(captions, Modifier.padding(16.dp)) {
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { SpeedPrefs.setCardDismissed(context, true); dismissed = true }) { Text(stringResource(R.string.ok)) }
                TextButton(onClick = { captions.set(true) }) { Text(stringResource(R.string.speed_turn_on)) }
            }
        }
    }
}

/** Settings > Transcription speed: the last speed test and the options for notes made without live captions. */
@Composable
fun SpeedSettingsSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val ui by SpeedController.state.collectAsState()
    var onlyCharging by remember { mutableStateOf(SpeedPrefs.onlyWhileCharging(context)) }
    var retries by remember { mutableStateOf(!SpeedPrefs.backgroundSkipRetries(context)) }
    var shortChunks by remember { mutableStateOf(SpeedPrefs.shortChunks(context)) }
    LaunchedEffect(Unit) { SpeedController.refresh(context) }

    val rtf = ui.record?.effectiveRtf
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.speed_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            val resultText = when {
                ui.running -> stringResource(R.string.speed_card_checking)
                rtf != null -> stringResource(
                    R.string.speed_result,
                    (if (ui.record?.timedOut == true) ">" else "") + String.format(Locale.US, "%.1f", rtf),
                    ui.model?.displayName ?: ""
                )
                else -> skipText(ui.skipped) ?: stringResource(R.string.speed_result_none)
            }
            Text(resultText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (ui.running) { Spacer(Modifier.height(4.dp)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
            OutlinedButton(onClick = { SpeedController.probe(context, force = true) }, enabled = !ui.running) {
                Text(stringResource(R.string.speed_test_now))
            }
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.speed_options_title), style = MaterialTheme.typography.titleSmall)
            ToggleRow(stringResource(R.string.speed_only_charging), stringResource(R.string.speed_only_charging_sub), onlyCharging) {
                onlyCharging = it; SpeedPrefs.setOnlyWhileCharging(context, it)
            }
            ToggleRow(stringResource(R.string.speed_retries), stringResource(R.string.speed_retries_sub), retries) {
                retries = it; SpeedPrefs.setBackgroundSkipRetries(context, !it)
            }
            ToggleRow(stringResource(R.string.speed_short_chunks), stringResource(R.string.speed_short_chunks_sub), shortChunks) {
                shortChunks = it; SpeedPrefs.setShortChunks(context, it)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(if (NativeLoader.variant == NativeVariant.DOTPROD) R.string.speed_build_fast else R.string.speed_build_standard),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
