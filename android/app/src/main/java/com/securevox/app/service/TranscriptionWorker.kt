package com.securevox.app.service

import android.content.Context
import android.content.pm.ServiceInfo
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.work.*
import com.securevox.app.R
import com.securevox.app.data.local.SecureVoxDatabase
import com.securevox.app.data.model.TranscriptSegment
import com.securevox.app.data.model.TranscriptionJob
import com.securevox.app.data.model.WordCodec
import com.securevox.app.data.model.TranscriptionStatus
import com.securevox.app.data.repository.RecordingRepository
import com.securevox.app.whisper.TranscriptionSegment as WhisperSegment
import com.securevox.app.whisper.WhisperLib
import com.securevox.app.engines.ChunkRequest
import com.securevox.app.engines.EngineManager
import com.securevox.app.engines.TranscriptionEngine
import com.securevox.app.engines.WhisperEngine
import com.securevox.app.speakers.ModelDownloader
import com.securevox.app.speakers.SpeakerDiarizer
import com.securevox.app.speakers.SpeakerLabels
import com.securevox.app.speakers.SpeakerPass
import com.securevox.app.speakers.SpeakerModels
import com.securevox.app.speakers.assignSpeakersByWord
import com.securevox.app.speakers.hasMultipleSpeakers
import com.securevox.app.presentation.settings.dataStore
import com.securevox.app.speed.DecodeSettings
import com.securevox.app.speed.Generations
import com.securevox.app.speed.SupersededException
import com.securevox.app.speed.DeviceConditions
import com.securevox.app.speed.JobConfig
import com.securevox.app.speed.JobControl
import com.securevox.app.speed.JobMachine
import com.securevox.app.speed.JobNotifications
import com.securevox.app.speed.JobState
import com.securevox.app.speed.JobStore
import com.securevox.app.speed.ModelGate
import com.securevox.app.speed.PaceEvent
import com.securevox.app.speed.PaceMonitor
import com.securevox.app.speed.PauseReason
import com.securevox.app.speed.TranscriptionScheduler
import com.securevox.app.speed.SpeedPolicy
import com.securevox.app.speed.SpeedPrefs
import com.securevox.app.speed.StopReasons
import com.securevox.app.speed.TranscriptionMode
import com.securevox.app.speed.toJob
import com.securevox.app.util.funnel.Step
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import com.securevox.app.whisper.WhisperModel
import com.securevox.app.SecureVoxApp
import com.securevox.app.util.CrashLogger
import com.securevox.app.util.MemoryPolicy
import com.securevox.app.util.funnel.FunnelHooks
import com.securevox.app.util.funnel.TranscribeFailClass
import com.securevox.app.util.funnel.Trigger
import com.securevox.app.util.funnel.funnel
import com.securevox.app.whisper.OutputScript
import com.securevox.app.whisper.WhisperLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import com.securevox.app.util.FailureReporter
import com.securevox.app.notify.TranscriptNotifier

/**
 * WorkManager Worker that transcribes one recording, in 30 s (or 15 s) chunks.
 *
 * Every run keeps a checkpoint in the jobs table (see [JobStore]): the chunk and segment the saved transcript ends at,
 * written in the same transaction as the chunk's segments. A run that is stopped (cancelled, low battery, Android's
 * foreground-service limit, a kill, an app update) therefore continues from the next chunk instead of starting over.
 * A [TranscriptionMode.BACKGROUND] job also pauses between chunks for low battery, battery saver and "only while charging",
 * runs one at a time in order (see [TranscriptionScheduler]), and never fails the queue behind it.
 */
class TranscriptionWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    companion object {
        private const val TAG = "TranscriptionWorker"
        const val KEY_RECORDING_ID = "recording_id"
        const val KEY_MODEL_NAME = "model_name"
        const val KEY_LANGUAGE = "language"
        /** What queued this run (see Trigger), for the on-phone usage ledger. Optional. */
        const val KEY_TRIGGER = "trigger"
        /** [TranscriptionMode.code] the job was queued with. Absent on requests queued by app versions before background mode. */
        const val KEY_MODE = "mode"
        /** [TranscriptionJob.generation] of the request: a worker whose generation no longer matches the row stands down. */
        const val KEY_GENERATION = "generation"
        const val KEY_PROGRESS = "progress"
        /** When this run began (epoch ms), reported with every progress update so the list can estimate time left. */
        const val KEY_STARTED_AT = "started_at_ms"
        /** The model file this run uses, reported with progress so the list can look up its measured speed. */
        const val KEY_MODEL = "model_file"
        const val TAG_TRANSCRIPTION = "transcription"
        const val TAG_RECORDING_PREFIX = "recording:"

        /** Progress as WorkManager reports it to the UI. */
        fun progressData(progress: Int, startedAtMs: Long, modelFile: String) = workDataOf(
            KEY_PROGRESS to progress,
            KEY_STARTED_AT to startedAtMs,
            KEY_MODEL to modelFile
        )

        // Whisper processes 30-second windows; chunk to this size to avoid OOM on large files.
        // 30s x 16000 samples/s = 480,000 samples = 1.8 MB as FloatArray. (15 s chunks: see DecodeSettings.)
        private const val DEFAULT_CHUNK_SAMPLES = 30 * 16000
        // 1-second overlap between chunks so words at boundaries aren't cut off.
        private const val OVERLAP_SAMPLES = 16000

        fun createWorkRequest(
            recordingId: String,
            modelName: String = "ggml-tiny.bin",
            language: String = "en",
            trigger: String = Trigger.AUTO.code,
            mode: TranscriptionMode? = null,
            constraints: Constraints? = null,
            backoffMinutes: Long = 0L,
            generation: Long = Generations.NONE,
            initialDelayMs: Long = 0L
        ): OneTimeWorkRequest {
            val inputData = workDataOf(
                KEY_RECORDING_ID to recordingId,
                KEY_MODEL_NAME to modelName,
                KEY_LANGUAGE to language,
                KEY_TRIGGER to trigger,
                *(if (mode != null) arrayOf(KEY_MODE to mode.code) else emptyArray()),
                *(if (generation != Generations.NONE) arrayOf(KEY_GENERATION to generation) else emptyArray())
            )

            return OneTimeWorkRequestBuilder<TranscriptionWorker>()
                .setInputData(inputData)
                .addTag(TAG_TRANSCRIPTION)
                .addTag("$TAG_RECORDING_PREFIX$recordingId")
                .apply {
                    if (constraints != null) setConstraints(constraints)
                    if (initialDelayMs > 0) setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
                    if (backoffMinutes > 0) setBackoffCriteria(BackoffPolicy.EXPONENTIAL, backoffMinutes, TimeUnit.MINUTES)
                }
                .build()
        }
    }

    private val database = SecureVoxDatabase.getInstance(applicationContext)
    private val repository = RecordingRepository(
        database.recordingDao(),
        database.transcriptSegmentDao()
    )
    private val jobStore = JobStore(applicationContext)

    override suspend fun doWork(): Result = withContext(Dispatchers.Default) {
        val recordingId = inputData.getString(KEY_RECORDING_ID)
            ?: return@withContext Result.failure()
        val modelName = inputData.getString(KEY_MODEL_NAME) ?: "ggml-base.bin"
        val language = inputData.getString(KEY_LANGUAGE) ?: "en"
        val requestedMode = TranscriptionMode.fromCode(inputData.getString(KEY_MODE))

        Log.i(TAG, "Starting transcription for recording: $recordingId")

        val requestedGeneration = inputData.getLong(KEY_GENERATION, Generations.NONE)
        var job: TranscriptionJob? = jobStore.get(recordingId)
        if (requestedMode != null && Generations.isSuperseded(job?.generation, requestedGeneration)) {
            // Queued as a job, but its row is gone (cancelled, or the recording deleted, while it waited its turn) or belongs to a
            // newer request for the same recording (re-transcribed with another model or language): this request stands down.
            Log.i(TAG, "No current job for $recordingId (cancelled or replaced); nothing to do")
            return@withContext Result.success()
        }
        // The generation this worker writes under: its request's, or (a request from an older app version) the row's.
        var generation = job?.generation ?: Generations.NONE
        var mode = job?.let { TranscriptionMode.fromCode(it.mode) } ?: requestedMode ?: TranscriptionMode.INSTANT
        // A background job must never fail the queue chained behind it: its outcome is on the recording instead.
        fun failedResult(): Result = if (mode == TranscriptionMode.BACKGROUND) Result.success() else Result.failure()
        // Ends this worker's own job as failed. When a newer request has replaced the job the recording belongs to that request:
        // nothing is deleted and the recording's status is left alone.
        // Pauses this worker's job and hands it back to the queue to be tried again after a delay that grows to a cap and resets with
        // progress (see PauseBackoff). A background worker then ends normally so the chain behind it keeps moving; the re-queued request
        // sits in the chain with the same generation, constraints and settings. Only the Instant path (no chain) asks WorkManager to retry.
        suspend fun deferPaused(reason: PauseReason, percent: Int): Result {
            if (!jobStore.pause(recordingId, generation, reason)) return Result.success() // replaced by a newer request: nothing to resume
            JobNotifications.postPaused(applicationContext, recordingId, reason, percent)
            if (mode != TranscriptionMode.BACKGROUND) return Result.retry()
            val row = jobStore.get(recordingId)
            if (row != null && row.generation == generation) {
                TranscriptionScheduler.reschedulePaused(applicationContext, row, inputData.getString(KEY_TRIGGER) ?: Trigger.AUTO.code)
            }
            return Result.success()
        }
        suspend fun failJob() {
            val owns = generation == Generations.NONE || jobStore.finish(recordingId, generation)
            if (owns) repository.updateTranscriptionStatus(recordingId, TranscriptionStatus.FAILED, 0)
        }

        // Tracked so a FAILED entry in the local log has real context (how far it got, how long
        // it ran) instead of just an exception message — Logcat's ring buffer can't be relied on
        // to still hold this by the time a user reports a problem.
        val transcriptionStartedAtMs = System.currentTimeMillis()
        var lastChunkIndexReached = -1
        var lastTotalChunks = -1
        // Speech engine for this recording (engines package); closed in the finally below.
        var engine: TranscriptionEngine? = null
        var whisperLibForAbort: WhisperLib? = null
        var gateHeld = false

        // Waiting for the charger, low battery, battery saver or low storage: do not even load the model.
        if (mode == TranscriptionMode.BACKGROUND && job != null) {
            val reason = JobMachine.pauseReason(DeviceConditions.read(applicationContext, job.onlyWhileCharging))
            if (reason != null) {
                Log.i(TAG, "Paused before starting: $reason")
                return@withContext deferPaused(reason, job.toJob().progressPercent)
            }
        }
        JobNotifications.clearPaused(applicationContext)

        // Confirmed root cause of "won't complete a transcript for meetings": this worker ran as
        // a plain background CoroutineWorker, which Android's WorkManager kills after roughly 10
        // minutes of execution. On-device whisper.cpp transcription of a real meeting-length
        // recording (45-90+ min, chunked at 30s each) routinely exceeds that on a mid-range
        // device. Promoting to a foreground service removes that background time limit — long
        // recordings now run for as long as they actually take, with a visible progress
        // notification instead of silently dying partway through.
        // Published right away (not only after the first chunk) so the list knows when this run began. For a resumed job
        // the start is moved back by the processing time already spent, so "time left" stays honest.
        val startedAtForUi = transcriptionStartedAtMs - (job?.activeMs ?: 0L)
        val startPercent = job?.toJob()?.progressPercent ?: 0
        setProgressAsync(progressData(startPercent, startedAtForUi, modelName))

        try {
            setForeground(createForegroundInfo(recordingId, mode, startPercent, null))
        } catch (e: Exception) {
            // Android 12+ can refuse a foreground service start from the background (and Android 15 after 6 h of dataSync in
            // 24 h). The job still runs as ordinary work, which Android may stop after about 10 minutes; the checkpoint makes
            // the next run continue where this one stopped.
            Log.w(TAG, "Could not promote to foreground service, continuing in background", e)
        }

        try {
            repository.updateTranscriptionStatus(recordingId, TranscriptionStatus.IN_PROGRESS, startPercent)

            val recording = repository.getRecordingById(recordingId)
            if (recording == null) {
                if (generation != Generations.NONE) jobStore.finish(recordingId, generation)
                return@withContext failedResult()
            }

            // One speech model in memory at a time (the probe and other notes included): wait here for our turn.
            ModelGate.lock(this@TranscriptionWorker)
            gateHeld = true

            val whisperLib = WhisperLib(applicationContext)
            whisperLibForAbort = whisperLib
            JobControl.register(recordingId, whisperLib)
            val modelManager = SecureVoxApp.instance.modelManager

            val whisperModel = WhisperModel.fromFileName(modelName) ?: WhisperModel.TINY
            // Usage ledger (on this phone only). WorkManager may re-run a killed job, so this is at-least-once.
            FunnelHooks.onTranscriptionStarted(
                funnel(), whisperModel, WhisperLanguage.fromCode(language), Trigger.fromCode(inputData.getString(KEY_TRIGGER)), recording.duration
            )

            if (!modelManager.isModelDownloaded(whisperModel)) {
                Log.e(TAG, "Model not downloaded: ${whisperModel.fileName}")
                FailureReporter.failure("transcription.run", reason = "model_missing", context = mapOf("model" to whisperModel.fileName))
                ledgerFailure(whisperModel, TranscribeFailClass.MODEL_MISSING, transcriptionStartedAtMs)
                failJob()
                return@withContext failedResult()
            }

            val modelPath = modelManager.getModelPath(whisperModel)
            Log.i(TAG, "Initializing Whisper with model: $modelPath")

            val initialized = whisperLib.initialize(modelPath)
            if (!initialized) {
                Log.e(TAG, "Failed to initialize Whisper model")
                FailureReporter.failure("transcription.run", reason = "model_init_failed", context = mapOf("model" to whisperModel.fileName))
                ledgerFailure(whisperModel, TranscribeFailClass.MODEL_INIT_FAILED, transcriptionStartedAtMs)
                failJob()
                return@withContext failedResult()
            }

            // Open audio file and get WAV metadata without loading the whole file
            val wavInfo = WavReader.readWavInfo(recording.audioFilePath)
            if (wavInfo == null) {
                Log.e(TAG, "Failed to parse WAV info")
                val missing = !File(recording.audioFilePath).exists()
                FailureReporter.failure("transcription.run", reason = if (missing) "audio_missing" else "audio_unreadable")
                ledgerFailure(whisperModel, TranscribeFailClass.AUDIO_UNREADABLE, transcriptionStartedAtMs)
                failJob()
                whisperLib.release()
                return@withContext failedResult()
            }

            // A request queued by an older app version has no job row yet: make one now (same settings as before: Instant).
            val audioFile = File(recording.audioFilePath)
            val totalAudioSamples = wavInfo.totalMonoSamples
            val jobRow: TranscriptionJob = job ?: run {
                val created = TranscriptionJob(
                    recordingId = recordingId, state = JobState.RUNNING.name, mode = mode.code, enqueuedAtMs = System.currentTimeMillis(),
                    modelFile = whisperModel.fileName, language = language, chunkSamples = DEFAULT_CHUNK_SAMPLES, retriesOff = false,
                    audioSizeBytes = audioFile.length(), audioModifiedMs = audioFile.lastModified(),
                    audioMs = totalAudioSamples * 1000L / DecodeSettings.SAMPLE_RATE,
                    totalChunks = (((totalAudioSamples + DEFAULT_CHUNK_SAMPLES - 1) / DEFAULT_CHUNK_SAMPLES).coerceAtLeast(1)).toInt(),
                    nextChunk = 0, nextSegmentIndex = 0, pause = null, onlyWhileCharging = false, expectedRtf = 0.0, activeMs = 0L,
                    generation = Generations.next(null, System.currentTimeMillis()), pauseCount = 0, updatedAtMs = System.currentTimeMillis()
                )
                jobStore.upsert(created)
                created
            }
            generation = jobRow.generation
            val chunkSamples = jobRow.chunkSamples
            var retriesOff = jobRow.retriesOff
            val totalChunks = (((totalAudioSamples + chunkSamples - 1) / chunkSamples).coerceAtLeast(1)).toInt()
            lastTotalChunks = totalChunks
            val totalAudioMs = totalAudioSamples * 1000L / DecodeSettings.SAMPLE_RATE

            // Continue from the checkpoint when everything it depends on is unchanged, else start over.
            val nowConfig = JobConfig(whisperModel.fileName, language, chunkSamples, retriesOff, audioFile.length(), audioFile.lastModified())
            val resume = JobMachine.resumePoint(jobRow.toJob().copy(totalChunks = totalChunks), nowConfig)
            if (resume.startChunk == 0) {
                if (resume.restarted) Log.i(TAG, "Checkpoint not reusable (${resume.why}); starting over")
                jobStore.restartFromBeginning(recordingId, generation)
            } else {
                Log.i(TAG, "Resuming at chunk ${resume.startChunk}/$totalChunks, segment ${resume.startSegmentIndex}")
                jobStore.trimToCheckpoint(recordingId, generation, resume.startSegmentIndex)
            }
            jobStore.setState(recordingId, generation, JobState.RUNNING)
            Log.i(TAG, "Audio: ${totalAudioSamples} samples, processing in $totalChunks chunks of $chunkSamples")

            var segmentIndex = resume.startSegmentIndex
            var activeMs = if (resume.startChunk > 0) jobRow.activeMs else 0L
            var monitor = PaceMonitor(mode, jobRow.expectedRtf.takeIf { it > 0.0 })
            var switchedNote: String? = null

            // Custom Dictionary: terms become the model's initial prompt, and the finished text is then
            // corrected to the user's spelling (see data/DictionaryCorrector.kt). Failure to read it never fails a recording.
            val dictionaryTerms = try {
                com.securevox.app.data.CustomDictionaryService.getInstance(applicationContext).getWords()
            } catch (e: Exception) {
                Log.w(TAG, "Could not read the custom dictionary", e)
                emptyList()
            }
            val dictionaryCorrector = com.securevox.app.data.DictionaryCorrector(dictionaryTerms)
            val dictionaryPrompt = com.securevox.app.data.promptFor(dictionaryTerms)

            // ENGINES: whisper.cpp unless the user installed a better engine for this language (see
            // engines/EngineRouter); an engine that fails to load or throws falls back to whisper.cpp.
            val activeEngine = EngineManager.createEngine(applicationContext, WhisperEngine(whisperLib), language, recordingId)
            engine = activeEngine

            // Android stops a worker (constraint lost, time limit, cancel) by cancelling this coroutine, but the native
            // decoder only notices at its next check: tell it to stop now instead of at the end of the chunk.
            val parentJob = currentCoroutineContext().job
            val loopEnd = coroutineScope {
                val watcher = launch {
                    try { awaitCancellation() } finally { if (parentJob.isCancelled) whisperLib.requestAbort() }
                }
                try {
                    var outcome: LoopEnd = LoopEnd.Finished
                    chunks@ for (chunkIdx in resume.startChunk until totalChunks) {
                        lastChunkIndexReached = chunkIdx

                        if (JobControl.isCancelled(recordingId, generation)) { outcome = LoopEnd.Cancelled; break@chunks }
                        if (!audioFile.exists()) { outcome = LoopEnd.AudioMissing; break@chunks }
                        if (mode == TranscriptionMode.BACKGROUND) {
                            val pause = JobMachine.pauseReason(DeviceConditions.read(applicationContext, jobRow.onlyWhileCharging))
                            if (pause != null) { outcome = LoopEnd.Paused(pause); break@chunks }
                        }

                        val chunkClockStart = SystemClock.elapsedRealtime()
                        val chunkStartSample = ChunkTiming.chunkStartSample(chunkIdx, chunkSamples, OVERLAP_SAMPLES)
                        val chunkEndSample = minOf(chunkStartSample + chunkSamples + OVERLAP_SAMPLES, totalAudioSamples.toInt())

                        val chunkData = WavReader.loadAudioChunk(wavInfo, chunkStartSample, chunkEndSample)
                        if (chunkData == null) {
                            Log.e(TAG, "Failed to load chunk $chunkIdx")
                            // The chunk is skipped, so the transcript silently has a gap: worth knowing about.
                            FailureReporter.failure("transcription.chunk", reason = "chunk_load_failed", context = mapOf("chunk" to chunkIdx.toString(), "chunks" to totalChunks.toString()))
                            // Still move the checkpoint on, or a resume would retry the unreadable chunk forever.
                            jobStore.commitChunk(recordingId, generation, emptyList(), chunkIdx + 1, segmentIndex, activeMs)
                            continue
                        }

                        val chunkOffsetMs = ChunkTiming.chunkOffsetMs(chunkStartSample)

                        // ENGINES dispatch hook: was whisperLib.transcribe(chunkData, language, onProgress).
                        val chunkSegments = try {
                            activeEngine.transcribe(
                                ChunkRequest(chunkData, language, if (chunkIdx > 0) OVERLAP_SAMPLES * 1000L / 16000L else 0L, dictionaryPrompt, retriesOff),
                                onProgress = { chunkProgress ->
                                    val overall = ((chunkIdx * 100 + chunkProgress) / totalChunks).coerceIn(0, 99)
                                    setProgressAsync(progressData(overall, startedAtForUi, whisperModel.fileName))
                                }
                            )
                        } catch (e: WhisperLib.AbortedException) {
                            // Stopped on purpose: by Cancel (see JobControl) or because Android is stopping this worker.
                            outcome = if (JobControl.isCancelled(recordingId, generation)) LoopEnd.Cancelled else LoopEnd.Stopped
                            break@chunks
                        }

                        // Adjust timestamps by chunk offset and filter out overlap duplicates
                        val overlapMs = ChunkTiming.overlapMs(chunkIdx, OVERLAP_SAMPLES)
                        // chunkOffsetMs already points at the chunk's first sample (overlap included), so
                        // a chunk-relative time maps to chunkOffsetMs + time. The old "- overlapMs" put
                        // every segment after the first chunk about one second too early.
                        val newSegments = chunkSegments
                            .filter { ChunkTiming.isNewSegment(it.startTimeMs, overlapMs) } // skip overlap from previous chunk
                            .map { seg ->
                                // Hinglish: Devanagari from the Hindi decoder is written in Roman letters, text and words alike.
                                val shown = OutputScript.apply(language, seg)
                                val (fixedText, fixedWords) = dictionaryCorrector.correctSegment(shown.text, shown.words)
                                TranscriptSegment(
                                    recordingId = recordingId,
                                    text = fixedText,
                                    startTimeMs = ChunkTiming.toRecordingMs(seg.startTimeMs, chunkOffsetMs),
                                    endTimeMs = ChunkTiming.toRecordingMs(seg.endTimeMs, chunkOffsetMs),
                                    segmentIndex = segmentIndex++,
                                    // Word timing: same offset as the segment; "" when none were produced.
                                    words = WordCodec.encode(fixedWords.map { it.shifted(chunkOffsetMs) })
                                )
                            }

                        val chunkWallMs = SystemClock.elapsedRealtime() - chunkClockStart
                        activeMs += chunkWallMs
                        // Save incrementally so partial results appear in UI during long transcriptions. The segments and the
                        // checkpoint are written together, so a kill at any moment resumes cleanly.
                        jobStore.commitChunk(recordingId, generation, newSegments, chunkIdx + 1, segmentIndex, activeMs)

                        val progress = ((chunkIdx + 1) * 100 / totalChunks).coerceIn(0, 99)
                        setProgressAsync(progressData(progress, startedAtForUi, whisperModel.fileName))
                        repository.updateTranscriptionStatus(recordingId, TranscriptionStatus.IN_PROGRESS, progress)

                        // Pace: tell the user when reality differs from what they were told, and move a note that cannot keep
                        // up with real time over to the background queue's settings.
                        val audioMsOfChunk = (chunkEndSample - chunkStartSample) * 1000L / DecodeSettings.SAMPLE_RATE
                        when (val event = monitor.onChunk(audioMsOfChunk, chunkWallMs)) {
                            PaceEvent.SwitchToBackground -> {
                                mode = TranscriptionMode.BACKGROUND
                                retriesOff = SpeedPrefs.decodeFor(applicationContext, TranscriptionMode.BACKGROUND).retriesOff
                                val observed = monitor.currentRtf ?: 0.0
                                jobStore.setModeAndSettings(recordingId, generation, mode, retriesOff, observed)
                                monitor = PaceMonitor(mode, observed.takeIf { it > 0.0 })
                                switchedNote = applicationContext.getString(R.string.notif_bg_switched)
                                funnel().step(Step.MODE_SWITCHED)
                                Log.i(TAG, "Slower than real time on chunk $chunkIdx: continuing as a background job")
                            }
                            is PaceEvent.UpdateEstimate -> jobStore.setExpectedRtf(recordingId, generation, event.rtf)
                            PaceEvent.None -> Unit
                        }
                        val remainingAudioMs = (totalAudioMs - (chunkIdx + 1).toLong() * chunkSamples * 1000L / DecodeSettings.SAMPLE_RATE).coerceAtLeast(0L)
                        val etaMin = monitor.currentRtf?.let { SpeedPolicy.etaMinutes(it, remainingAudioMs, margin = 1.0) }
                            ?.takeIf { remainingAudioMs > 0 }
                        try {
                            setForeground(createForegroundInfo(recordingId, mode, progress, etaMin, switchedNote))
                        } catch (e: Exception) {
                            Log.w(TAG, "Could not update foreground notification", e)
                        }
                        Log.i(TAG, "Chunk $chunkIdx/$totalChunks done, ${newSegments.size} segments, progress=$progress%")
                    }
                    outcome
                } finally {
                    watcher.cancel()
                }
            }

            when (val end = loopEnd) {
                LoopEnd.Finished -> Unit
                LoopEnd.Cancelled -> {
                    // JobControl already removed the row and marked the recording; the partial transcript stays.
                    Log.i(TAG, "Cancelled by the user at chunk $lastChunkIndexReached")
                    JobControl.clear(recordingId, generation)
                    return@withContext Result.success()
                }
                LoopEnd.AudioMissing -> {
                    Log.e(TAG, "Audio file disappeared during the job")
                    FailureReporter.failure("transcription.run", reason = "audio_missing", context = progressContext(lastChunkIndexReached, lastTotalChunks, transcriptionStartedAtMs))
                    ledgerFailure(whisperModel, TranscribeFailClass.AUDIO_UNREADABLE, transcriptionStartedAtMs)
                    failJob()
                    return@withContext failedResult()
                }
                is LoopEnd.Paused -> {
                    Log.i(TAG, "Pausing: ${end.reason}")
                    return@withContext deferPaused(end.reason, ((lastChunkIndexReached) * 100 / totalChunks).coerceIn(0, 99))
                }
                LoopEnd.Stopped -> {
                    // Not asked for by us: WorkManager is stopping this run. Surface it as a cancellation so the catch below records why.
                    currentCoroutineContext().ensureActive()
                    // Stopped because a newer request replaced this one: nothing to resume, and the new job must not be touched.
                    if (!jobStore.setState(recordingId, generation, JobState.PAUSED, PauseReason.SYSTEM_STOP)) return@withContext Result.success()
                    return@withContext Result.retry()
                }
            }

            // Remember how fast this phone ran this model, so the next run can show an honest estimate up front. Only the
            // time spent working counts: waiting for the charger or the next window must not make the phone look slow.
            TranscriptionEta.measuredSpeed(processingMs = activeMs, audioMs = totalAudioMs)
                ?.let { TranscriptionSpeedStore.put(applicationContext, whisperModel.fileName, it) }

            // Free the Whisper model before the speaker pass loads its own models.
            activeEngine.close()
            whisperLib.release()
            labelSpeakers(recordingId, recording.audioFilePath)

            // Finish only our own job: if a newer request replaced it while the last chunk was being saved, this run's result
            // is not the one the user asked for, and the recording belongs to the newer request.
            if (generation != Generations.NONE && !jobStore.finish(recordingId, generation)) return@withContext Result.success()
            val producedText = segmentIndex > 0
            // Rating moment, counted where the work finishes so it is not lost when no screen is up (or the app is dead).
            // Nothing asks here: a screen that shows the result does (AskForRatingWhenSettled).
            if (producedText) {
                com.kreativekoala.ratingkit.RatingKit.recordSuccess(applicationContext)
                com.securevox.app.feedback.Activation.coreDone()
                com.securevox.app.presentation.components.EnjoyMoment.onTranscriptionFinished(applicationContext)
            }
            repository.updateTranscriptionStatus(recordingId, TranscriptionStatus.COMPLETED, 100)
            Log.i(TAG, "Transcription completed: $segmentIndex total segments")
            FunnelHooks.onTranscriptionCompleted(
                funnel(), whisperModel, activeMs, totalAudioMs, noSpeech = !producedText
            )

            // Tell the user it is ready (skipped when notifications are off or they are already looking at it).
            val latestTitle = repository.getRecordingById(recordingId)?.title ?: recording.title
            TranscriptNotifier.notifyReady(applicationContext, recordingId, latestTitle, hasTranscript = producedText)

            Result.success()

        } catch (e: CancellationException) {
            // Android stopped this run (a constraint was lost, the foreground service hit its time limit, an update, a cancel).
            // Record why while the checkpoint is still valid, then let the cancellation propagate: WorkManager restarts it.
            withContext(NonCancellable) {
                val pause = StopReasons.pauseFor(stopReasonOrUnknown())
                if (pause != null && !JobControl.isCancelled(recordingId, generation) && jobStore.get(recordingId)?.generation == generation) {
                    jobStore.setState(recordingId, generation, JobState.PAUSED, pause)
                    JobNotifications.postPaused(applicationContext, recordingId, pause, (lastChunkIndexReached.coerceAtLeast(0) * 100 / lastTotalChunks.coerceAtLeast(1)).coerceIn(0, 99))
                }
            }
            throw e
        } catch (e: SupersededException) {
            // A newer request for this recording replaced our job while we were working: stand down, touching nothing.
            Log.i(TAG, "Request for $recordingId was replaced by a newer one; stopping")
            Result.success()
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "OOM during transcription — device RAM too low", e)
            FailureReporter.failure("transcription.run", e, reason = "oom", context = progressContext(lastChunkIndexReached, lastTotalChunks, transcriptionStartedAtMs))
            ledgerFailure(WhisperModel.fromFileName(modelName), TranscribeFailClass.OOM, transcriptionStartedAtMs)
            failJob()
            logFailureToDisk(
                recordingId, "OutOfMemoryError", e.message,
                transcriptionStartedAtMs, lastChunkIndexReached, lastTotalChunks
            )
            failedResult()
        } catch (e: Exception) {
            // Storage is full (SQLite reports it as "full" or as a disk I/O error): the saved part is intact, each chunk is one
            // transaction. Wait until there is room, then continue from the checkpoint instead of failing the note.
            if (e is SQLiteFullException || e is SQLiteDiskIOException) {
                Log.w(TAG, "Storage full; pausing", e)
                return@withContext deferPaused(PauseReason.STORAGE_LOW, (lastChunkIndexReached.coerceAtLeast(0) * 100 / lastTotalChunks.coerceAtLeast(1)).coerceIn(0, 99))
            }
            // The user deleted the recording while it was being transcribed: the segment insert hit the
            // foreign key. Nothing to repair and nothing to report; the transcript has nowhere to go.
            val stillThere = try { repository.getRecordingById(recordingId) != null } catch (_: Exception) { true }
            if (RecordingGone.deletedMidRun(e, stillThere)) {
                Log.i(TAG, "Recording $recordingId was deleted during transcription; stopping quietly")
                return@withContext failedResult()
            }
            Log.e(TAG, "Transcription failed", e)
            FailureReporter.failure("transcription.run", e, context = progressContext(lastChunkIndexReached, lastTotalChunks, transcriptionStartedAtMs))
            ledgerFailure(WhisperModel.fromFileName(modelName), TranscribeFailClass.OTHER, transcriptionStartedAtMs)
            failJob()
            logFailureToDisk(
                recordingId, e.javaClass.simpleName, e.message,
                transcriptionStartedAtMs, lastChunkIndexReached, lastTotalChunks
            )
            failedResult()
        } finally {
            whisperLibForAbort?.let { JobControl.unregister(recordingId, it) }
            engine?.close() // ENGINES: also frees the alternative engine on failure/cancel (idempotent)
            // The speech model (hundreds of MB) must not outlive a paused, stopped or failed run: a worker that
            // is retried later loads its own. Idempotent: the success path has already released it.
            whisperLibForAbort?.release()
            if (gateHeld) ModelGate.unlock(this@TranscriptionWorker)
        }
    }

    /** How the loop over the chunks ended. */
    private sealed interface LoopEnd {
        data object Finished : LoopEnd
        data object Cancelled : LoopEnd
        data object AudioMissing : LoopEnd
        data object Stopped : LoopEnd
        data class Paused(val reason: PauseReason) : LoopEnd
    }

    // The stop reason exists from Android 12 (API 31); before that every stop is "unknown", which resumes from the checkpoint like any other.
    private fun stopReasonOrUnknown(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) try { stopReason } catch (e: Exception) { WorkInfo.STOP_REASON_UNKNOWN }
        else WorkInfo.STOP_REASON_UNKNOWN

    /**
     * Optional second pass: labels who is speaking. It must never fail the transcription, so
     * any problem (models missing, too little memory, an error in the native library) just
     * leaves the transcript unlabelled. The work itself lives in [SpeakerPass].
     */
    private suspend fun labelSpeakers(recordingId: String, audioPath: String) {
        val enabled = applicationContext.dataStore.data.first()[SpeakerLabels.KEY_ENABLED] ?: false
        if (!enabled) {
            SpeakerLabels.setSkipNote(applicationContext, recordingId, null)
            return
        }
        SpeakerPass(applicationContext, repository)
            .run(recordingId, audioPath, SpeakerLabels.chosenCount(applicationContext, recordingId), SpeakerPass.Mode.FIRST_TIME)
    }

    private fun ledgerFailure(model: WhisperModel?, failure: TranscribeFailClass, startedAtMs: Long) {
        FunnelHooks.onTranscriptionFailed(funnel(), model, failure, System.currentTimeMillis() - startedAtMs)
    }

    /** Counters only (how far it got); nothing from the recording itself. */
    private fun progressContext(chunk: Int, chunks: Int, startedAtMs: Long): Map<String, String> = mapOf(
        "chunk" to chunk.toString(),
        "chunks" to chunks.toString(),
        "stage" to (if (System.currentTimeMillis() - startedAtMs < 10_000) "early" else "running")
    )

    /**
     * Appends a diagnostic entry to the local on-device failure log for a FAILED transcription.
     * This covers the case that actually bit us in production: a stall with no exception thrown
     * still hits one of these catch blocks via the coroutine's cancellation/failure path, but even
     * when it doesn't, having duration + chunk progress on disk for the exception cases we DO see
     * is what lets a "Report a Problem" email actually be diagnosable instead of just "it failed".
     */
    private fun logFailureToDisk(
        recordingId: String,
        exceptionType: String,
        exceptionMessage: String?,
        startedAtMs: Long,
        lastChunkIndexReached: Int,
        totalChunks: Int
    ) {
        val durationSeconds = (System.currentTimeMillis() - startedAtMs) / 1000
        CrashLogger.appendEntry(
            applicationContext,
            "TRANSCRIPTION FAILED\n" +
                "recordingId=$recordingId\n" +
                "exception=$exceptionType: ${exceptionMessage ?: "(no message)"}\n" +
                "durationSeconds=$durationSeconds\n" +
                "chunkReached=${if (lastChunkIndexReached >= 0) lastChunkIndexReached else "n/a"}" +
                "/${if (totalChunks > 0) totalChunks else "n/a"}"
        )
    }

    private fun createForegroundInfo(
        recordingId: String, mode: TranscriptionMode, progress: Int, etaMinutes: Int?, note: String? = null
    ): ForegroundInfo {
        val notification = JobNotifications.progress(applicationContext, recordingId, mode, progress, etaMinutes, note)
        // dataSync is the foreground service type this work runs under: see the justification in docs/background-transcription.md.
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(JobNotifications.ONGOING_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(JobNotifications.ONGOING_ID, notification)
        }
    }

    /** Used by WorkManager to start the foreground service before doWork runs (and by expedited work); the percent is refreshed from doWork. */
    override suspend fun getForegroundInfo(): ForegroundInfo =
        createForegroundInfo(inputData.getString(KEY_RECORDING_ID).orEmpty(), TranscriptionMode.fromCode(inputData.getString(KEY_MODE)) ?: TranscriptionMode.INSTANT, 0, null)
}
