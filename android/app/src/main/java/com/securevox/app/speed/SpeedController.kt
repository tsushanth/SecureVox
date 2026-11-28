package com.securevox.app.speed

import android.content.Context
import androidx.datastore.preferences.core.stringPreferencesKey
import com.securevox.app.SecureVoxApp
import com.securevox.app.presentation.settings.dataStore
import com.securevox.app.util.funnel.ModeDim
import com.securevox.app.util.funnel.SpeedBucket
import com.securevox.app.util.funnel.Step
import com.securevox.app.util.funnel.funnel
import com.securevox.app.whisper.ModelSelection
import com.securevox.app.whisper.WhisperLanguage
import com.securevox.app.whisper.WhisperModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Process-wide state of the speed probe for the screens (the card on the recordings screen and the Settings section show
 * the same thing). The probe itself never touches the UI thread: [probe] launches it on its own scope.
 */
object SpeedController {

    data class UiState(
        val running: Boolean = false,
        val model: WhisperModel? = null,
        val language: WhisperLanguage? = null,
        val record: ProbeRecord? = null,
        val skipped: ProbeSkip? = null
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** The model and language the next note would use (saved choice if installed, else the best installed one). Null when no model is installed. */
    suspend fun target(context: Context): Pair<WhisperModel, WhisperLanguage>? {
        val app = context.applicationContext
        val prefs = app.dataStore.data.first()
        val language = prefs[stringPreferencesKey("selected_language")]?.let { WhisperLanguage.fromCode(it) } ?: WhisperLanguage.fromDeviceLocale()
        val saved = prefs[stringPreferencesKey("selected_model")]?.let { WhisperModel.fromFileName(it) } ?: WhisperModel.DEFAULT
        val manager = SecureVoxApp.instance.modelManager
        val installed = WhisperModel.available.filter { manager.isModelDownloaded(it) }.toSet()
        val model = ModelSelection.effective(saved, installed, language) ?: return null
        return model to language
    }

    /** Shows what is already known for the current target without measuring anything. */
    fun refresh(context: Context) {
        scope.launch {
            val (model, language) = target(context) ?: return@launch
            _state.value = _state.value.copy(model = model, language = language, record = SpeedAdvisor.probeRecord(context, model, language))
        }
    }

    /**
     * Probes the current target when it has never been probed (or the saved result is stale), or always when [force].
     * Does nothing if a probe is already running.
     */
    fun probe(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        if (_state.value.running) return
        scope.launch {
            val (model, language) = target(app) ?: run {
                // No model installed: say so instead of leaving the card on "Checking how fast this phone is".
                _state.value = UiState(skipped = ProbeSkip.MODEL_MISSING)
                return@launch
            }
            _state.value = UiState(running = true, model = model, language = language, record = _state.value.record)
            val outcome = try {
                SpeedProbe(app).run(model, language, force)
            } catch (e: Exception) {
                ProbeOutcome.Skipped(ProbeSkip.FAILED)
            }
            if (outcome is ProbeOutcome.Done && !outcome.fromCache) {
                // Usage ledger (on this phone only): a bucket, never the number or the device.
                val rtf = outcome.record.effectiveRtf
                funnel().step(
                    Step.SPEED_PROBED,
                    SpeedBucket.of(rtf, outcome.record.timedOut),
                    if (SpeedPolicy.decide(rtf, SpeedProbe.isLowRamDevice(app)) == TranscriptionMode.INSTANT) ModeDim.INSTANT else ModeDim.BACKGROUND
                )
            }
            _state.value = when (outcome) {
                is ProbeOutcome.Done -> UiState(model = model, language = language, record = outcome.record)
                is ProbeOutcome.Skipped -> UiState(
                    model = model, language = language, record = SpeedAdvisor.probeRecord(app, model, language), skipped = outcome.reason
                )
            }
        }
    }
}
