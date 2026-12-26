package com.securevox.app.feedback

import com.kreativekoala.usersignal.LifecycleEvent
import com.securevox.app.util.funnel.Dim
import com.securevox.app.util.funnel.ImportFailClass
import com.securevox.app.util.funnel.MicResult
import com.securevox.app.util.funnel.StartFailClass
import com.securevox.app.util.funnel.Step
import com.securevox.app.util.funnel.TranscribeFailClass
import com.securevox.app.util.funnel.ValueKind

/**
 * Feature events (owner 2026-12-26, "start the missing feature events"): selected on-phone ledger steps are also sent as id-free
 * daily counters on the review-card path ([RatingCounters], Supabase app_lifecycle.prompt_counters, family pulse, event shown).
 * Owner rule: content stays on the phone, metrics go to the server. Each counter is the ledger's step name, optionally with one
 * closed-set value from the ledger's enums (mic answer, export kind, failure class) appended: `<code>[_<value>]`, e.g.
 * `recording_started`, `mic_result_granted`, `value_action_export_txt`. Two long failure names are shortened (`rec_start_failed`,
 * `transcribe_failed`) so that every name plus the ".robot_maybe" tag fits the server's 48 characters. No install id, no date per
 * install, no version, no titles, transcript text, file names or durations. Debug builds send nothing (RatingCounters).
 *
 * `first_open` and the first finished transcription are already counted once per install by [Activation]; here
 * `transcription_completed` counts every finished transcription.
 */
object StepCounters {
    /** Steps that are counted. Anything else stays in the ledger only. */
    val COUNTED: Set<Step> = setOf(
        Step.SETUP_SHOWN, Step.SETUP_SKIPPED, Step.DOWNLOAD_STARTED, Step.DOWNLOAD_COMPLETED, Step.DOWNLOAD_FAILED,
        Step.MIC_RESULT, Step.RECORDING_STARTED, Step.RECORDING_START_FAILED, Step.IMPORT_STARTED, Step.IMPORT_FAILED,
        Step.TRANSCRIPTION_COMPLETED, Step.TRANSCRIPTION_FAILED, Step.TRANSCRIPT_VIEWED, Step.VALUE_ACTION,
    )

    /** The counter trigger for a step, or null when the step is not counted. Pure, unit tested. */
    fun trigger(step: Step, dims: Array<out Dim>): String? {
        if (step !in COUNTED) return null
        // Only these enums may add a value to the name: all short, closed sets.
        val value = dims.firstOrNull { it is MicResult || it is ValueKind || it is StartFailClass || it is ImportFailClass || it is TranscribeFailClass }
        val base = when (step) {
            Step.RECORDING_START_FAILED -> "rec_start_failed"
            Step.TRANSCRIPTION_FAILED -> "transcribe_failed"
            else -> step.code
        }
        val full = base + (value?.let { "_" + it.code } ?: "")
        return if (full.length <= MAX_LEN) full else base
    }

    /** 48 (server pattern) minus ".robot_maybe" (the longest tag RatingCounters may append). */
    const val MAX_LEN = 36

    /** Called by the ledger for every step (FunnelHolder.install in SecureVoxApp). Never throws. */
    fun onStep(step: Step, dims: Array<out Dim>) {
        try { trigger(step, dims)?.let { RatingCounters.count(it, LifecycleEvent.SHOWN) } } catch (_: Throwable) {}
    }
}
