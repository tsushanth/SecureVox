package com.securevox.app.whisper

import android.content.Context
import com.securevox.app.data.model.WordTiming
import com.securevox.app.speed.NativeLoader
import com.securevox.app.speed.ThreadPolicy
import com.securevox.app.util.MiniJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Kotlin wrapper for whisper.cpp native library.
 * Provides speech-to-text transcription using OpenAI's Whisper model.
 */
class WhisperLib(private val context: Context) {

    companion object {
        private const val TAG = "WhisperLib"
    }

    init {
        // Loads the dot-product build when this phone provably has the instructions, else the baseline (speed/NativeLoader).
        NativeLoader.ensureLoaded(context)
    }

    private var contextPtr: Long = 0

    /** Thrown by [transcribe] when [requestAbort] stopped it: the partial result is discarded. */
    class AbortedException : RuntimeException("transcription aborted")

    /**
     * Stops the running [transcribe] as soon as the native decoder next checks (within a fraction of a second, not at
     * the end of the 30 s chunk). Safe from any thread. One request stops one [transcribe] (or prevents the next from
     * starting); it does not affect other WhisperLib instances.
     */
    fun requestAbort() = synchronized(abortLock) {
        abortRequested = true
        if (contextPtr != 0L) setAbort(contextPtr, true)
    }

    // The Kotlin request flag and the native flag are always changed together, under this lock: a request and a clear can never
    // interleave into "native flag set, request flag clear", which would stop the next chunk at once and silently drop it.
    private val abortLock = Any()

    @Volatile
    private var abortRequested = false

    private fun clearAbort() = synchronized(abortLock) {
        abortRequested = false
        if (contextPtr != 0L) setAbort(contextPtr, false)
    }

    /**
     * Initialize the Whisper context with a model file.
     * @param modelPath Path to the GGML model file
     * @return true if initialization succeeded
     */
    suspend fun initialize(modelPath: String): Boolean = withContext(Dispatchers.IO) {
        if (contextPtr != 0L) {
            freeContext(contextPtr)
        }
        contextPtr = NativeLoader.guardedNative { initContext(modelPath) }
        contextPtr != 0L
    }

    /**
     * Initialize with a model from assets.
     * Copies the model to internal storage if needed.
     */
    suspend fun initializeFromAsset(assetName: String): Boolean = withContext(Dispatchers.IO) {
        val modelFile = File(context.filesDir, "models/$assetName")

        if (!modelFile.exists()) {
            modelFile.parentFile?.mkdirs()
            try {
                context.assets.open(assetName).use { input ->
                    FileOutputStream(modelFile).use { output ->
                        input.copyTo(output)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Failed to copy model from assets", e)
                return@withContext false
            }
        }

        initialize(modelFile.absolutePath)
    }

    /**
     * Transcribe audio samples.
     * @param audioData PCM audio samples at 16kHz, mono, float32
     * @param language Language code (e.g., "en", "auto" for detection)
     * @param onProgress Progress callback (0-100)
     * @param fast Trade accuracy for a bounded, short run time (live captions)
     * @param prompt Optional hint (the user's Custom Dictionary terms) given to the model as its initial prompt
     * @return List of transcription segments
     */
    suspend fun transcribe(
        audioData: FloatArray,
        language: String = "en",
        onProgress: ((Int) -> Unit)? = null,
        fast: Boolean = false,
        prompt: String = "",
        /** True: no retry at a higher temperature (batch jobs). Live captions ([fast]) never retry either. */
        retriesOff: Boolean = false,
        threads: Int = ThreadPolicy.threads(Runtime.getRuntime().availableProcessors())
    ): List<TranscriptionSegment> = withContext(Dispatchers.Default) {
        if (contextPtr == 0L) {
            throw IllegalStateException("Whisper context not initialized")
        }

        // An abort asked for between chunks must not start another one. The native flag is cleared here, never inside the native
        // call, so a request that lands between this check and the call still stops it.
        if (abortRequested) { clearAbort(); throw AbortedException() }
        val callback = onProgress?.let { ProgressCallback(it) }
        val jsonResult = NativeLoader.guardedNative { transcribeAudio(contextPtr, audioData, language, callback, fast, prompt, retriesOff, threads) }
        if (abortRequested) { clearAbort(); throw AbortedException() }
        // The loaded native build ran a whole chunk: it is proven on this phone (clears the crash-loop guard).
        NativeLoader.markRunSucceeded()

        parseSegments(jsonResult)
    }

    /** Timers of the last [transcribe] call, for the speed probe: encoder ms per window and the number of tokens in the result. */
    fun lastTimings(): Timings? {
        if (contextPtr == 0L) return null
        val t = getTimings(contextPtr)
        return if (t.size == 2) Timings(t[0].toDouble(), t[1].toInt()) else null
    }

    data class Timings(val encodeMsPerWindow: Double, val tokens: Int)

    /**
     * Check if the loaded model is multilingual.
     */
    fun isMultilingual(): Boolean {
        return contextPtr != 0L && isMultilingual(contextPtr)
    }

    /**
     * Get system info for debugging.
     */
    fun getSystemInfoString(): String = getSystemInfo()

    /**
     * Release native resources.
     */
    fun release() {
        if (contextPtr != 0L) {
            freeContext(contextPtr)
            contextPtr = 0
        }
    }

    private fun parseSegments(json: String): List<TranscriptionSegment> = parseWhisperSegments(json)

    // JNI methods
    private external fun initContext(modelPath: String): Long
    private external fun freeContext(contextPtr: Long)
    private external fun transcribeAudio(
        contextPtr: Long,
        audioData: FloatArray,
        language: String,
        progressCallback: ProgressCallback?,
        fast: Boolean,
        prompt: String,
        noFallback: Boolean,
        threads: Int
    ): String
    private external fun setAbort(contextPtr: Long, abort: Boolean)
    private external fun getTimings(contextPtr: Long): FloatArray
    private external fun getSystemInfo(): String
    private external fun isMultilingual(contextPtr: Long): Boolean
}

/**
 * A single transcription segment with timing information.
 */
data class TranscriptionSegment(
    val text: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    /** Word times relative to this transcribe() call's audio; empty when not requested or unusable. */
    val words: List<WordTiming> = emptyList()
)

/**
 * Parses the JSON from the native bridge: `[{"text","start","end"[,"tokens":[[tok,startMs,endMs]..]]}]`.
 * Pure function so it can be unit tested. Segments with no text (after stripping [BLANK_AUDIO]-style
 * markers) are dropped, as before; segments without usable tokens simply have no words.
 */
fun parseWhisperSegments(json: String): List<TranscriptionSegment> {
    if (json.isEmpty() || json == "[]") return emptyList()
    val list = MiniJson.parse(json) as? List<*> ?: return emptyList()
    val segments = ArrayList<TranscriptionSegment>(list.size)
    for (item in list) {
        val obj = item as? Map<*, *> ?: continue
        val text = (obj["text"] as? String ?: continue).trim().let { NonSpeech.strip(it) }
        if (text.isEmpty()) continue
        val startMs = (obj["start"] as? Double ?: 0.0).toLong()
        val endMs = (obj["end"] as? Double ?: 0.0).toLong()
        segments.add(TranscriptionSegment(text, startMs, endMs, wordsOf(obj["tokens"], text, startMs, endMs)))
    }
    return segments
}

private fun wordsOf(tokens: Any?, text: String, startMs: Long, endMs: Long): List<WordTiming> {
    val list = tokens as? List<*> ?: return emptyList()
    val timed = list.mapNotNull { t ->
        val triple = t as? List<*> ?: return@mapNotNull null
        if (triple.size != 3) return@mapNotNull null
        TokenTime(
            triple[0] as? String ?: return@mapNotNull null,
            (triple[1] as? Double)?.toLong() ?: -1L,
            (triple[2] as? Double)?.toLong() ?: -1L
        )
    }
    // Markers like [BLANK_AUDIO] are stripped from the segment text; drop them from the words too.
    val words = groupTokensIntoWords(timed).filter { NonSpeech.strip(it.text).isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    // Only trust the words if they spell exactly what the segment says.
    val joined = joinWords(words.map { it.text })
    if (joined.filterNot { it.isWhitespace() } != text.filterNot { it.isWhitespace() }) return emptyList()
    return repairWordTimes(words, startMs, endMs)
}

/**
 * Progress callback for JNI.
 */
class ProgressCallback(private val onProgress: (Int) -> Unit) {
    @Suppress("unused") // Called from JNI
    fun onProgress(progress: Int) {
        onProgress.invoke(progress)
    }
}
