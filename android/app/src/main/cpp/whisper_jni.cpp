#include <jni.h>
#include <android/log.h>
#include <string>
#include <vector>
#include <thread>
#include <atomic>
#include <map>
#include <mutex>
#include "whisper.h"
#include "whisper_json.h"

#define TAG "WhisperJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

// Global context holder
static whisper_context* g_context = nullptr;

// One abort flag per context, set from Kotlin (WhisperLib.requestAbort) to stop that context's running whisper_full early:
// a Cancel tap, a pause for low battery or an Android foreground-service timeout must not wait for a 30 second chunk that
// may take minutes on a slow phone. Per context so the live-caption pass and a background job cannot abort each other.
// std::map nodes are stable, so the flag's address handed to whisper stays valid until freeContext erases it.
static std::mutex g_abort_mutex;
static std::map<jlong, std::atomic<bool>> g_abort_flags;

static std::atomic<bool>* abort_flag_for(jlong ctx) {
    std::lock_guard<std::mutex> lock(g_abort_mutex);
    return &g_abort_flags[ctx];
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_securevox_app_whisper_WhisperLib_initContext(
    JNIEnv* env,
    jobject /* this */,
    jstring modelPath) {

    const char* path = env->GetStringUTFChars(modelPath, nullptr);
    LOGI("Loading model from: %s", path);

    struct whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;  // CPU only for maximum compatibility

    whisper_context* ctx = whisper_init_from_file_with_params(path, cparams);
    env->ReleaseStringUTFChars(modelPath, path);

    if (ctx == nullptr) {
        LOGE("Failed to load model");
        return 0;
    }

    LOGI("Model loaded successfully");
    abort_flag_for(reinterpret_cast<jlong>(ctx))->store(false);
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL
Java_com_securevox_app_whisper_WhisperLib_freeContext(
    JNIEnv* env,
    jobject /* this */,
    jlong contextPtr) {

    auto* ctx = reinterpret_cast<whisper_context*>(contextPtr);
    if (ctx != nullptr) {
        whisper_free(ctx);
        {
            std::lock_guard<std::mutex> lock(g_abort_mutex);
            g_abort_flags.erase(contextPtr);
        }
        LOGI("Context freed");
    }
}

JNIEXPORT jstring JNICALL
Java_com_securevox_app_whisper_WhisperLib_transcribeAudio(
    JNIEnv* env,
    jobject /* this */,
    jlong contextPtr,
    jfloatArray audioData,
    jstring language,
    jobject progressCallback,
    jboolean fast,
    jstring prompt,
    jboolean noFallback,
    jint threads) {

    auto* ctx = reinterpret_cast<whisper_context*>(contextPtr);
    if (ctx == nullptr) {
        LOGE("Context is null");
        return env->NewStringUTF("");
    }

    // Get audio data
    jsize audioLen = env->GetArrayLength(audioData);
    jfloat* audioPtr = env->GetFloatArrayElements(audioData, nullptr);

    LOGI("Transcribing %d samples", audioLen);

    // Get language
    const char* lang = env->GetStringUTFChars(language, nullptr);
    LOGI("Transcribing with language: %s", lang);

    // Optional initial prompt (the user's Custom Dictionary terms): biases decoding towards those spellings.
    std::string promptText;
    if (prompt != nullptr) {
        const char* p = env->GetStringUTFChars(prompt, nullptr);
        if (p != nullptr) {
            promptText = p;
            env->ReleaseStringUTFChars(prompt, p);
        }
    }

    // Configure whisper parameters
    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = true;
    params.print_special = false;
    params.translate = false;
    params.language = lang;
    // Kotlin decides the thread count (speed/ThreadPolicy) so the speed probe and real jobs use the same number.
    params.n_threads = threads > 0 ? (int)threads : std::min(4, (int)std::thread::hardware_concurrency());
    params.offset_ms = 0;
    params.no_context = true;
    params.single_segment = false;
    if (!promptText.empty()) {
        params.initial_prompt = promptText.c_str();  // promptText outlives whisper_full below
    }

    // Word timing: ask whisper.cpp for per-token times (cheap, runs after each segment is
    // decoded, does not change the decoded text). Live captions ('fast') never need them.
    params.token_timestamps = !fast;

    if (fast || noFallback) {
        // Batch jobs (retries off): never retry at a higher temperature. With Hindi this is the difference between about
        // 1x and 4x real time on a small phone (hindi-eval/lowend-performance.md). Live captions always run this way.
        params.temperature_inc = 0.0f;
    }

    if (fast) {
        // Live captions: a late answer is worthless, so never retry at a higher temperature
        // (that alone can turn a 2s pass into 20s on noisy audio). Shortening the encoder
        // window (audio_ctx) and no_timestamps were both tried and returned empty text.
        params.temperature_inc = 0.0f;
    }

    // The flag is NOT reset here: a request that landed just before this call must still stop it. Kotlin (WhisperLib) clears it
    // when it has acted on an abort, so a stale request cannot stop a later call either.
    std::atomic<bool>* abortFlag = abort_flag_for(contextPtr);
    params.abort_callback = [](void* user_data) -> bool {
        return static_cast<std::atomic<bool>*>(user_data)->load(std::memory_order_relaxed);
    };
    params.abort_callback_user_data = abortFlag;

    // Progress callback
    jclass callbackClass = nullptr;
    jmethodID onProgressMethod = nullptr;

    if (progressCallback != nullptr) {
        callbackClass = env->GetObjectClass(progressCallback);
        onProgressMethod = env->GetMethodID(callbackClass, "onProgress", "(I)V");
    }

    struct CallbackData {
        JNIEnv* env;
        jobject callback;
        jmethodID method;
    };

    CallbackData cbData = { env, progressCallback, onProgressMethod };

    params.progress_callback_user_data = &cbData;
    params.progress_callback = [](struct whisper_context* /*ctx*/,
                                   struct whisper_state* /*state*/,
                                   int progress,
                                   void* user_data) {
        auto* data = static_cast<CallbackData*>(user_data);
        if (data->callback != nullptr && data->method != nullptr) {
            data->env->CallVoidMethod(data->callback, data->method, progress);
        }
    };

    // Run transcription. Timers are reset so getTimings() reports this call only (the speed probe reads them).
    whisper_reset_timings(ctx);
    int result = whisper_full(ctx, params, audioPtr, audioLen);

    env->ReleaseFloatArrayElements(audioData, audioPtr, JNI_ABORT);
    env->ReleaseStringUTFChars(language, lang);

    if (result != 0) {
        LOGE("Transcription failed with code: %d", result);
        return env->NewStringUTF("");
    }

    // Build result JSON: segments, plus per-token times for word timing when requested.
    int numSegments = whisper_full_n_segments(ctx);
    std::string jsonResult = wjson::segments_to_json(ctx, params.token_timestamps);

    LOGI("Transcription complete: %d segments", numSegments);
    return env->NewStringUTF(jsonResult.c_str());
}

JNIEXPORT void JNICALL
Java_com_securevox_app_whisper_WhisperLib_setAbort(
    JNIEnv* /* env */,
    jobject /* this */,
    jlong contextPtr,
    jboolean abort) {
    if (contextPtr == 0) return;
    // Look up only: never create an entry (a late call after freeContext must not resurrect one).
    std::lock_guard<std::mutex> lock(g_abort_mutex);
    auto it = g_abort_flags.find(contextPtr);
    if (it != g_abort_flags.end()) it->second.store(abort == JNI_TRUE, std::memory_order_relaxed);
}

// [encode ms per run (one 30 s window), tokens in the result] of the last transcribeAudio call on this context. The speed
// probe takes the decoder's cost from the wall time minus one encoder run: whisper.cpp's own per-step counters count every
// parallel greedy decoder (best_of = 5), so they do not mean "tokens" and are not used.
JNIEXPORT jfloatArray JNICALL
Java_com_securevox_app_whisper_WhisperLib_getTimings(
    JNIEnv* env,
    jobject /* this */,
    jlong contextPtr) {
    jfloat out[2] = {0.f, 0.f};
    auto* ctx = reinterpret_cast<whisper_context*>(contextPtr);
    if (ctx != nullptr) {
        whisper_timings* t = whisper_get_timings(ctx);
        if (t != nullptr) {
            out[0] = t->encode_ms;
            delete t;  // whisper_get_timings returns a heap copy that the caller owns
        }
        int tokens = 0;
        for (int i = 0; i < whisper_full_n_segments(ctx); ++i) tokens += whisper_full_n_tokens(ctx, i);
        out[1] = (jfloat) tokens;
    }
    jfloatArray arr = env->NewFloatArray(2);
    env->SetFloatArrayRegion(arr, 0, 2, out);
    return arr;
}

JNIEXPORT jstring JNICALL
Java_com_securevox_app_whisper_WhisperLib_getSystemInfo(
    JNIEnv* env,
    jobject /* this */) {

    const char* sysInfo = whisper_print_system_info();
    return env->NewStringUTF(sysInfo);
}

JNIEXPORT jboolean JNICALL
Java_com_securevox_app_whisper_WhisperLib_isMultilingual(
    JNIEnv* env,
    jobject /* this */,
    jlong contextPtr) {

    auto* ctx = reinterpret_cast<whisper_context*>(contextPtr);
    if (ctx == nullptr) return JNI_FALSE;

    return whisper_is_multilingual(ctx) ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
