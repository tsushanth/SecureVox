package com.securevox.app.speed

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.securevox.app.R
import java.util.Locale

private const val TEN_MINUTES_MS = 10 * 60_000L

/** "about N min for 10 min of audio" for the rtf the phone measured, or null before any measurement. */
@Composable
private fun backgroundLabel(rtf: Double?): String =
    if (rtf != null) stringResource(R.string.speed_mode_background_eta, SpeedPolicy.etaMinutes(rtf, TEN_MINUTES_MS))
    else stringResource(R.string.speed_mode_background)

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

/**
 * Shown on the recordings screen once a model is installed: measures the phone once (in the background, never blocking the
 * list) and then tells the user plainly which way their notes will be transcribed, with a one-tap way to choose the other.
 */
@Composable
fun SpeedModeCard(enabled: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val ui by SpeedController.state.collectAsState()
    var dismissed by remember { mutableStateOf(SpeedPrefs.cardDismissed(context)) }
    var choice by remember { mutableStateOf(SpeedPrefs.choice(context)) }

    // First use of this model for this language: look at what is known, and measure if nothing valid is saved. Not while
    // recording. This runs whether or not the card was dismissed: dismissing hides the card, it must never stop the phone
    // from being measured again after an update, a new phone, or an expired or skipped result (cached results return at once).
    LaunchedEffect(enabled) {
        if (enabled) {
            SpeedController.refresh(context)
            SpeedController.probe(context)
        }
    }
    if (!enabled || dismissed) return

    val rtf = ui.record?.effectiveRtf
    val lowRam = SpeedProbe.isLowRamDevice(context)
    val recommended = SpeedPolicy.decide(rtf, lowRam, ModeChoice.AUTO)
    val selected = when (choice) {
        ModeChoice.AUTO -> recommended
        ModeChoice.INSTANT -> TranscriptionMode.INSTANT
        ModeChoice.BACKGROUND -> TranscriptionMode.BACKGROUND
    }

    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (ui.running || (ui.record == null && ui.skipped == null)) {
            Text(stringResource(R.string.speed_card_checking), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            return@Column
        }
        if (ui.record == null) {
            // Could not measure now (hot, busy, little memory): say so once and keep Background as the safe default.
            skipText(ui.skipped)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            TextButton(onClick = { SpeedPrefs.setCardDismissed(context, true); dismissed = true }) { Text(stringResource(R.string.not_now)) }
            return@Column
        }
        Text(stringResource(R.string.speed_card_title), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(if (recommended == TranscriptionMode.INSTANT) R.string.speed_card_fast else R.string.speed_card_background),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            val modes = listOf(TranscriptionMode.INSTANT to stringResource(R.string.speed_mode_instant), TranscriptionMode.BACKGROUND to backgroundLabel(rtf))
            for ((mode, label) in modes) {
                val on = selected == mode
                val onClick = {
                    val c = if (mode == TranscriptionMode.INSTANT) ModeChoice.INSTANT else ModeChoice.BACKGROUND
                    SpeedPrefs.setChoice(context, c); choice = c
                    SpeedPrefs.setCardDismissed(context, true); dismissed = true
                }
                if (on) Button(onClick = onClick, modifier = Modifier.weight(1f)) { Text(label) }
                else OutlinedButton(onClick = onClick, modifier = Modifier.weight(1f)) { Text(label) }
            }
        }
        TextButton(onClick = { SpeedPrefs.setCardDismissed(context, true); dismissed = true }) { Text(stringResource(R.string.not_now)) }
    }
}

/** Settings > Transcription: the mode, the last speed test, and the batch-job options. */
@Composable
fun SpeedSettingsSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val ui by SpeedController.state.collectAsState()
    var choice by remember { mutableStateOf(SpeedPrefs.choice(context)) }
    var onlyCharging by remember { mutableStateOf(SpeedPrefs.onlyWhileCharging(context)) }
    var retries by remember { mutableStateOf(!SpeedPrefs.backgroundSkipRetries(context)) }
    var shortChunks by remember { mutableStateOf(SpeedPrefs.shortChunks(context)) }
    LaunchedEffect(Unit) { SpeedController.refresh(context) }

    val rtf = ui.record?.effectiveRtf
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.speed_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            val options = listOf(
                ModeChoice.AUTO to stringResource(R.string.speed_mode_auto),
                ModeChoice.INSTANT to stringResource(R.string.speed_mode_instant),
                ModeChoice.BACKGROUND to backgroundLabel(rtf)
            )
            for ((value, label) in options) {
                Row(
                    Modifier.fillMaxWidth().selectable(selected = choice == value, role = Role.RadioButton) {
                        choice = value; SpeedPrefs.setChoice(context, value)
                    },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = choice == value, onClick = null)
                    Text(label, Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp), style = MaterialTheme.typography.bodyLarge)
                }
            }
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
