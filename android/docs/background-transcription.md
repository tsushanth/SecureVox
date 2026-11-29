# Background transcription, speed test and dot-product build

Design note for the PR that adds a background (non-real-time) transcription mode. Everything runs on the phone: no cloud
fallback, no new network call, no new SDK, no new permission (the foreground-service permission, the notification permission
and the foreground service type were already declared).

## What the user sees

One switch, in Settings: **Show live captions while recording** ("Uses more battery on some phones. The saved transcript is made when you
stop."). There is no mode to pick. The default is Automatic, which the user never sees as a word: captions are on when the speed test
says the phone keeps up (or when there is no result yet) and off when it does not. Only when Automatic turned them off for a slow phone
does one plain line appear under the switch, and once on the recordings screen with a one-tap **Turn on**: "We turned live captions off
because this phone cannot keep up; you can turn them on." and "10 minutes of audio takes about N minutes on this phone." A tap on the switch
saves the user's own answer, which then wins over the speed test. Under "Transcription speed" sit the last test, **Test speed now**, and the
options for notes made without live captions (**Only while charging**, **Retry unclear parts**, **Shorter pieces (15 s)**).

Internally the switch is the old three-way choice, stored as before (`ModeChoice`: INSTANT = on, BACKGROUND = off, AUTO), so nothing in the
speed test, the thresholds, the decision or the switch-when-it-cannot-keep-up rule changed. `LiveCaptionsSetting` holds the pure rules.

What differs between the two states, with the code that proves it (the two code paths take the same time for the same audio and both keep
going when the app is left or the screen is locked):

| | Captions on (code: Instant) | Captions off (code: Background) | Evidence |
|---|---|---|---|
| Live captions while recording | can appear | none | `LiveCaptionPolicy.allowed` (`SpeedPolicy.kt`) |
| Low battery (15% or less), battery saver, low storage | keeps transcribing | pauses between chunks, resumes later, but not while the phone is charging (low battery and battery saver; low storage and "only while charging" are separate rules) | `TranscriptionWorker`: pause checks run only `if (mode == BACKGROUND)`; `TranscriptionScheduler`: battery-not-low and storage-not-low constraints only on background requests; `JobMachine.pauseReason` |
| "Only while charging" | not applicable | waits for the charger when switched on | `onlyWhileCharging = mode == BACKGROUND && ...` in `TranscriptionScheduler.enqueue` |
| Retry unclear parts, Shorter pieces | not used | apply (both default to the same as captions on) | `SpeedPrefs.decodeFor` |
| Cannot keep up with the audio | moves itself to the captions-off way after two slow chunks | n/a | `PaceMonitor`, `SWITCH_CHUNKS` |
| Leaving the app, locking the screen | keeps going | keeps going | both run `setForeground(...)` in `TranscriptionWorker` (dataSync foreground service, notification with Cancel) |
| Interrupted (killed, update, system stop) | resumes from the last saved chunk | resumes from the last saved chunk | `commitChunk` after every chunk, `JobMachine.resumePoint`, `Result.retry()` |
| Total time | same | same unless paused or the options above are changed | same engine, `DecodeSettings` |

Carry-over from earlier installs (`LiveCaptionsSetting.migrate`, once per preferences file): a "Live captions" switch the user had turned off
stays off; otherwise a saved Instant becomes on, a saved Background becomes off, and Automatic or nothing stays Automatic. The speed files are
not backed up, so a restored phone migrates again from the backed-up switch and measures the new phone itself; the migration never touches
the speed test results, so it does not cause a new test.

- A note that is paused shows "Paused: ..." notices and a progress notification with the time left and **Cancel**. Partial text is saved after
  every chunk and shows in the note while it runs. When it finishes, the existing "Transcript ready" notification opens it.
- The language card from #33 is untouched.

## Pieces

| Piece | File | Notes |
|---|---|---|
| Decisions (pure, unit tested) | `speed/SpeedPolicy.kt` | thresholds as constants: `INSTANT_MAX_RTF = 0.7`, low-RAM `0.5`, `ETA_MARGIN = 1.3`, switch after 2 chunks over 1.0x, estimate follows after 2 chunks 30% over |
| Queue state machine (pure) | `speed/JobMachine.kt` | QUEUED, RUNNING, PAUSED(reason), DONE, FAILED, CANCELLED; resume point; pause rules |
| Probe | `speed/SpeedProbe.kt`, `ProbeClip.kt`, `assets/probe/` | two CC0 clips under 5 s (Common Voice), see below |
| Queue + checkpoint table | `data/model/TranscriptionJob.kt`, `TranscriptionJobDao.kt`, Room 5 to 6 | one row per unfinished job; deleted when done or cancelled |
| Scheduler | `speed/TranscriptionScheduler.kt` | instant jobs as before; background jobs appended to ONE unique chain (`securevox-background-queue`), so one runs at a time, in order |
| Worker | `service/TranscriptionWorker.kt` | resumes from the checkpoint; pace monitor; pauses between chunks |
| Notifications, Cancel | `speed/JobNotifications.kt`, `JobControl.kt` | Cancel marks the job and stops the native decoder; it never cancels the WorkManager chain |
| Native variants | `cpp/CMakeLists.txt`, `speed/NativeVariant.kt`, `NativeLoader.kt` | baseline NEON and dot-product copies, chosen at run time |
| Model catalogue | `whisper/ModelCatalogue.kt`, `WhisperModel.TINY_HI` | compact Hindi model, OFF by default |

## Speed probe

When: at first use of a model for a language (the card, after the model is installed) and on demand (Settings). Never at install.

1. **Guard** (does not decide the mode): `isLowRamDevice`, free memory above the kill threshold against the model's peak (Tiny 300 MB,
   Base 600 MB, Small 1.3 GB, times 1.5), and `PowerManager.currentThermalStatus` (moderate or worse: no probe, try later).
   Also refused under battery saver (many phones lower the CPU limits) and when the app is not on screen, and a pass the user walks away from is discarded:
   a backgrounded process gets smaller, slower cores. Only one speech model is ever in memory (`ModelGate`): the probe only try-locks it and reports "busy" while a note holds it;
   a note that arrives during the probe waits for it (at most the 40 s watchdog). A probe that cannot run is not stored and is tried again whenever the recordings screen is usable.
2. **Measure**: transcribe the bundled clip for the language (Hindi clip for Hindi and Hinglish, English clip otherwise), same native build, same thread count
   (`ThreadPolicy`), same decoder settings as a background job (retries on unless the user switched them off; the setting is part of the cache key). A 40 s watchdog aborts a hopeless phone (recorded as "slower than 40 s / clip", which means Background).
3. **Project**: whisper always encodes a full 30 s window, so timing a 4 s clip and dividing by 4 would overstate the cost of a real note two- to
   three-fold (it would call an English-Tiny Pixel "1.5x real time" when it is 0.4x). The probe reads the encoder time per window from
   whisper's own timer, takes the decoder time as wall time minus one encoder run, and rebuilds a 30 s chunk from them:
   `windows x encoder + decoder time per audio second x 30`, with `windows = ceil(tokens in chunk / 220) + 1`. Checked against the
   Pixel numbers in `hindi-eval/lowend-performance.md`: Hindi projects 1.19 (measured 1.08 to 1.17), English 0.41 (measured 0.39 to 0.41).
   The unit tests pin these.
4. **Decide**: Instant only if the projected real-time factor is at most 0.7 (0.5 on `isLowRamDevice` phones); else Background. No result
   (timeout, nothing measured) means Background. The user's choice always wins.
5. **Cache key**: device model, SoC, ABI, dot-product yes/no, model file and its SHA-256, clip language, threads, native build + whisper.cpp version, retries setting.
   The app version is NOT in the key (it was, and every update orphaned the saved result). A change of any of the others is a new key, so a re-probe. Also re-probed after 30 days, or after 24 h
   if free memory is now under half of what it was, or on request. The probe runs silently whenever the recordings screen is usable, whether or not the card was dismissed: dismissing hides the card, it
   never stops the phone from being measured. With NO result at all (new phone, cleared data, changed native build) Automatic keeps the app's old behaviour (Instant, still protected by the pace monitor) and
   live captions stay on until the silent probe has a result; only a real measurement, including a timed-out one, sends notes to Background.
   The result, the card-dismissed answer, the speed choices and the crash guard are in `securevox_speed` / `securevox_probe`, excluded from Auto Backup, Android 12 cloud backup and device transfer, so a restore onto a new phone starts clean.
6. **ETA**: `real-time factor x audio length x 1.3` (the margin stands for burst vs sustained speed), shown as whole minutes rounded up. A real finished run of the same model replaces the probe figure.
   Another model's probe is scaled by the measured ratio Tiny : Base : Small = 1 : 2 : 7 with an extra 1.25 margin.
7. **Monitor and switch**: each chunk is timed. Two chunks in a row more than 30% over the promised pace update the on-screen estimate. An Instant job that is behind real
   time (over 1.0x) for two chunks in a row continues as a Background job (decoder settings per Settings) and the notification says so. Switching happens inside the running worker, from the
   checkpoint, so nothing is redone.

Clips: `assets/probe/probe_hi.wav` (Common Voice 17.0 `common_voice_hi_23827803`, 4.0 s) and `probe_en.wav` (`common_voice_en_105031`, 3.2 s), 16 kHz mono PCM, CC0 1.0
(Common Voice is a CC0 corpus; taken from a CC0-tagged mirror of the test split). Real human speech on purpose; text-to-speech decodes too easily. The Hindi clip was checked with the
compact Hindi model on a Mac build of the same whisper.cpp: it decodes to the exact sentence in 61 tokens.

## Background jobs

- **Queue**: `TranscriptionScheduler.enqueue` writes a job row and appends one WorkRequest to the unique chain with `ExistingWorkPolicy.APPEND_OR_REPLACE`. Constraints on every background request: battery not low, storage not low, and
  charging when "Only while charging" is on (default off; Wi-Fi is irrelevant, there is no network use). The worker always ends a background job with success (failures are recorded on the recording), so one bad job never blocks the ones behind it.
  Cancel never uses `WorkManager.cancel*` on a chain link, because that also cancels everything queued behind it: it marks the job and aborts the native decoder.
- **Checkpoint**: after every chunk, the chunk's segments and `nextChunk` / `nextSegmentIndex` / processing time are written in ONE Room transaction. A kill at any instant leaves "chunk saved and counted" or "not saved and not counted".
  On the next run `JobMachine.resumePoint` continues from the checkpoint when model, language, chunk length, retry setting and the audio file (size, modified time) are unchanged, else starts over. Segments beyond the checkpoint are trimmed.
- **Pause and resume**: low battery (15%), battery saver and "only while charging" are checked between chunks and before the model is loaded (nothing is loaded just to pause); WorkManager's own constraints cover the same
  conditions between runs and wake the job when they clear. A pause shows a notice ("Paused: waiting for the charger"). Battery saver has no WorkManager constraint, so a paused background worker ends normally and re-queues its own job (same generation, settings and constraints) after 1, 2, 4, 8 minutes, then every 15 (`PauseBackoff`; WorkManager's own backoff has no cap below 5 hours); progress resets the count. The estimate is promised only for a note that starts now: a note that waits for the charger, battery, storage, battery saver or the notes ahead of it is shown the reason instead ("Waits for the charger, then runs in the background"), because a deferred start begins in the background, where Android may refuse the foreground service and run it in slices of about ten minutes.
- **Stopped by the system** (a constraint lost, the Android 15 foreground-service limit, an app update, a kill): the coroutine is cancelled, the native decoder is told to abort within a fraction of a second, the reason is recorded
  (`StopReasons`), and WorkManager runs it again from the checkpoint. After a process death the table is repaired at start-up (`RUNNING` becomes `PAUSED`).
- **Failures**: model file missing, audio file deleted mid-job, unreadable audio: the recording is marked failed (retry button, as before), the row is removed, the queue continues. Storage full (`SQLiteFullException`): pause until space is back.
  Recording deleted mid-job: the foreign key makes the next insert fail and the job ends quietly, as before. Out of memory: failed, queue continues.
- **Notifications**: the foreground notification (progress bar, percent, "about N min left", Cancel, tap opens the note) and a plain "paused" notice. Titles never contain the recording's name (lock screen).

## Foreground service type: `dataSync`, kept

Decision: keep `dataSync` (already declared and shipped), do not switch to `mediaProcessing`.

- Android's list of types describes **dataSync** as "Data transfer operations, such as ... Local file processing"
  (https://developer.android.com/develop/background-work/services/fgs/service-types). Transcribing a file on the phone is local file processing.
- **mediaProcessing** is described there as "time-consuming operations on media assets, like converting media to different formats", and the Android 15 data-sync page
  (https://developer.android.com/about/versions/15/changes/datasync-migration) recommends it for transcoding. Speech to text produces text, not a converted media asset, so the fit is arguable; more importantly the type
  **only exists from Android 15** (https://developer.android.com/develop/background-work/services/fgs/timeout says it was added in Android 15), and the phones this feature is for run Android 10 to 13. We would need dataSync for them anyway and would
  carry two declarations and two reviews.
- Both types have the same limit on Android 15: 6 hours per 24 hours, tracked separately, with `Service.onTimeout` and an ANR if the service does not stop
  (https://developer.android.com/develop/background-work/services/fgs/timeout). The limit resets when the user brings the app to the foreground.
- **Long jobs and the limit**: WorkManager 2.10.0 is used (was 2.9.0). From 2.10 it stops a foreground worker whose type timed out and reports `STOP_REASON_FOREGROUND_SERVICE_TIMEOUT`; 2.10.0-alpha03 fixed the ANR
  when a dataSync worker timed out (https://developer.android.com/jetpack/androidx/releases/work). The worker records `FGS_TIMEOUT`, keeps its checkpoint, and WorkManager runs it again. If Android then refuses the foreground
  start ("Time limit already exhausted for foreground service type dataSync"), `setForeground` throws, the worker catches it and keeps working as ordinary background work (about 10 minutes per run), each run continuing from the checkpoint. Opening the app resets the limit.
  A 60 minute Hindi note at 3x real time takes about 3 hours, inside the limit; the limit matters for several long notes in one day on a very slow phone.
- **Why a long-running worker and not expedited work**: expedited work is for short tasks (https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work: "best fits short tasks that start immediately and complete within a few minutes") and cannot
  carry the battery and charging constraints. Long-running workers are the documented route for "crunching on an ML model locally" (https://developer.android.com/develop/background-work/background-tasks/persistent/how-to/long-running).
- A risk to the owner's decision: the Android 15 page steers apps away from dataSync for anything but transfers, so a Play reviewer may ask why. The answer is the "Local file processing" line above. If the answer is no, the fallback is
  `mediaProcessing` on Android 15 and up with dataSync below (one-line change in `createForegroundInfo` plus the manifest type list and permission).

Manifest declarations (unchanged by this PR, listed for the Play form): `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`; `androidx.work.impl.foreground.SystemForegroundService` with `foregroundServiceType="dataSync"`.
New in this PR: a non-exported `JobControlReceiver` (the notification's Cancel button).

### Notification permission

`POST_NOTIFICATIONS` is still asked once, with a reason first, the first time a transcription is queued (existing behaviour in `RecordingsScreen`). If it is denied the foreground service still runs and the work still completes: the progress
notification, the Cancel button, the paused notice and the "ready" notice are simply not shown. Progress is still shown in the note list, and cancel is still possible from the note. Android lists the app in "Active apps" (Android 13 and up) while the service runs.

### Draft for the Play Console "Foreground service permissions" declaration (not submitted)

Foreground service type: **Data sync** (`FOREGROUND_SERVICE_DATA_SYNC`). Policy page: https://support.google.com/googleplay/android-developer/answer/13392821

- *What does your app do with this foreground service?* "SecureVox transcribes the user's own voice recordings and imported audio files into text, entirely on the phone. Speech recognition is long-running local file processing: on a slower phone a
  10 minute recording can take 10 to 40 minutes. When the user records or imports a file, or queues a note, the work runs as a foreground service with an ongoing notification that shows progress, the time left and a Cancel button. No data is
  transferred over a network by this service."
- *Is it started by a user action?* "Yes. It starts when the user stops a recording, imports a file, or taps retry, and it ends when the transcript is finished or the user cancels."
- *What happens to the user if the service cannot run?* "Android stops ordinary background work after about 10 minutes, so a long transcription would stop part-way. The app saves its progress after every 30 second chunk and continues later, but the user would wait much longer and see no progress."
- *Why not another API?* "WorkManager is used; the long-running (foreground) form of WorkManager is the documented route for local, long computations that are important to the user. Expedited work and short services are for tasks of a few minutes."
- *Video:* a screen recording is required by the form and is not part of this PR (needs a phone run).

## Dot-product native build

`CMakeLists.txt` builds two complete copies of the speech library for arm64-v8a: `libwhisper_jni.so` (`-march=armv8-a+fp+simd`, as before) and `libwhisper_jni_dotprod.so` (`-march=armv8.2-a+fp16+dotprod`, the level the report measured: encoder 27 to 33% faster, Hindi
real-time factor 1.1 to 0.88 on four little cores). The other ABIs (armeabi-v7a, x86_64) get the baseline only. Both are in the same APK; no Play Feature Delivery.

**How a SIGILL is prevented** (the compiler may use dot-product and half-precision instructions anywhere in the second copy):

1. `NativeLoader` loads the dot-product copy only if `CpuFeatures.hasDotprod` says yes. Evidence is the kernel's `AT_HWCAP` from `/proc/self/auxv` (the kernel advertises only features that **every** core has, which matters because threads land on any core on big.LITTLE chips) and the
   per-core `Features` lines of `/proc/cpuinfo`. Both `asimddp` and `asimdhp` (half precision) are required, because the build uses both. If either source is present and says no, it is no. If neither can be read, it is no.
2. Only `arm64-v8a` as the primary ABI (`Build.SUPPORTED_ABIS[0]`).
3. Crash-loop guard (`VariantGuard`): SIGILL cannot be caught, so an "in flight" marker is written to disk (`commit()`) before native code of the dot-product build runs (the library load, each model load, each decode) and cleared when it returns or throws.
   A process that finds the marker at start counts ONE crash; two crashes before the build has ever finished a decode switch it off. Launches that never run the build count nothing (the first version counted launches, so three launches that looked at a screen switched it off for good).
   After the first finished decode the marker is no longer written, so later kills (memory, OEM task killers) are never blamed on the build. A disabled build is tried again after 14 days or when the app version changes, with one strike left.
   The required features are the five the compiler may use under `-march=armv8.2-a`: dot product, half-precision vectors, LSE atomics, rounding multiply and CRC32, in a 64-bit process.
4. If the library is missing from the APK (`UnsatisfiedLinkError`), the baseline loads.
5. Checked in the built libraries with `llvm-objdump`: the dot-product copy has 356 `sdot` instructions across the K-quant and q8_0 dot kernels and 29 half-precision vector instructions; the baseline copy has none outside two hand-written
   inline-assembly kernels in ggml (`ggml_gemm_q4_0_4x4_q8_0`, `ggml_gemv_q4_0_4x4_q8_0`, 168 `sdot`). Those two are in the app today (unchanged by this PR) and run only for the special repacked `Q4_0_4_4` weight type; the models the app ships and the one
   catalogue entry (f16, q5_1) never use them. A future model in that format would need a check first.
6. Cortex-A53 phones (Helio G25/G35, Snapdragon 4xx and similar) have no dot product and keep the baseline. The unit tests cover an A53 fixture, an A55 fixture, other ABIs, missing evidence, a vetoing core and the guard.

The native library also gained: a per-context abort flag (stop within a fraction of a second, used by Cancel, constraint stops and the probe watchdog), a `noFallback` flag (temperature fallback off), the thread count from Kotlin and a timing read-out for the probe.

### Size

Debug APK A/B against the #33 head is in the PR description. The dot-product copy is 2,073,200 bytes raw (792 KB gzipped), arm64-v8a only (an app bundle ships it only to arm64 phones); the two probe clips are 230 KB raw (206 KB gzipped).
APKs store native libraries uncompressed on this app's minSdk/targetSdk, so the installed-APK growth is the raw size.

## Decoder and chunk settings for background jobs

- **Retries (temperature fallback) stay ON** in background jobs, as in Instant ones; "Retry unclear parts" in Settings turns them off for speed. This was the other way round in the first version of this PR
  (retries off by default, "accuracy not measured"). Measured on a Mac (`tools/lang-bench/background-decoding-results.md`): with retries off the compact Hindi tiny model is 18.2 WER points worse on 8.7 minutes of long audio
  [4.1, 34.3] with 4 repetition loops against 1, the base model 7.3 worse with 7 loops against 1; English is unchanged; short clean clips are identical. Retries cost Hindi 2.3x (tiny) and 1.6x (base) the CPU time;
  the probe clip is too clean to trigger them, so the probe-based estimate for Hindi is multiplied by 2.3 when retries are on. A capped retry (at most three attempts) looked as accurate at about 1.3x to 1.6x the no-retry cost; the
  intervals are wide, so it is the first thing to evaluate on real recordings, not a default.
- **15 s chunks**: off by default and the description says accuracy is lower: on stitched audio they cost English 7 to 12 WER points (significant); Hindi is not distinguishable from no difference (wide intervals).
  They are blind cuts every 15 s; the Hindi evaluation's advice is VAD-cut 5 to 15 s chunks, which is a different, unbuilt thing.

## Model catalogue entry: compact Hindi (OFF)

`WhisperModel.TINY_HI`: `ggml-tiny-hi-q5_1.bin`, 32,152,690 bytes, SHA-256 `ddd08df3d88366cf7659154ecf91a498771e7e981693ac1525b2e71a64fcde40` (matches `hindi-eval/models-final/collabora-tiny-hi-q5_1.bin`),
source `collabora/whisper-tiny-hindi`, **CC BY 4.0**. The file is not in the repository or the APK. It is invisible (not listed, not downloaded, not recommended, no licence text) unless the build is given both:

```
./gradlew assembleRelease -PcompactHindiEnabled=true -PcompactHindiUrl=https://<our host>/ggml-tiny-hi-q5_1.bin
```

An enabled entry with no `https://` URL stays off. When on: offered instead of Small for Devanagari Hindi on phones with under 3.0e9 bytes of reported RAM (the app's own "Small will likely fail" line), listed in the model picker for Hindi and Auto-detect only,
no memory warning at any RAM, downloaded and checked like the other models (size and SHA-256), and the Licences screen shows the attribution (creator, licence and link, "converted to ggml and quantised to q5_1"). Hinglish is not offered it (Roman-letter output with this model is untested).
`ModelCatalogue.HINDI_COMPACT_TIER` is a placeholder (FAIR) until `hindi-eval/REPORT.md` has the accuracy under this app's settings: change that one line from the report.

## Telemetry

None added. The app's usage ledger (Settings > On this phone) records, on the phone only, a speed bucket and the chosen mode (`SPEED_PROBED`) and a mode switch (`MODE_SWITCHED`); it contains no device name or number and leaves the phone only if the user attaches it to a problem report.
There is no existing "share anonymous usage statistics" switch and no custom-event pipeline (the opt-in crash reporter sends failures only), so the aggregate probe upload from the brief is **not implemented**.
TODO if wanted: a new opt-in event `speed_probe` {device model, model id, RTF bucket, retries off, dot-product yes/no}, sent only with the existing crash-report consent.
Draft Data safety line for that case (text only): "Diagnostics: if you turn on anonymous diagnostics, the app can send how fast speech recognition ran on your phone (a speed range, your phone model, which speech model). Never your recordings, transcripts or any content. Not linked to you. Off by default."

## Not validated

- **The 0.7 threshold has no data from a real low-end phone.** Every low-end figure in the report is the Pixel's little-core measurement times a factor from Arm and Geekbench figures (plus or minus 40% at best).
- **The probe sees a burst, not sustained speed.** A cool phone for four seconds; a long note on a thin phone throttles over minutes. The 1.3 ETA margin and the switch-to-Background monitor are the only guards, and neither was tested on throttling hardware.
- **Hindi decoder steps vary with the speech.** The probe clip is read, clean speech from one speaker; a conversational note can be denser or sparser. The projection assumes the clip's tokens per second holds for the whole note.
- Nothing here was run on a phone: the native build, the dot-product copy, the foreground service, the notifications, the checkpoint and resume path and the card are compiled and unit-tested only.
- Accuracy on real recordings of any of the three decoder choices: the Mac measurement uses 40 short read clips and 9 stitched minute-long files (no pauses, no real speech), n is small and the intervals are wide.
  The fp16 dot-product copy was exercised on a Mac with Apple clang, not on a phone with the NDK's. Accuracy of the compact Hindi model in this app (and as f16: only the q5_1 files were available).
- Android 15 timeout behaviour (`adb shell am compat enable FGS_INTRODUCE_TIME_LIMITS com.securevox.app` and the `data_sync_fgs_timeout_duration` device config are the test recipe from the Android docs).

## What to tell users about phones that kill background apps

Some makers stop apps that run for a long time, even with a foreground service (Xiaomi, Oppo, Vivo, OnePlus, Realme, Huawei and some Samsung settings). The notification keeps Android's own rules satisfied, but those add-ons are stricter. If a background note stops
part-way: keep the notification visible (do not swipe the app away from recents on Xiaomi/Oppo/Vivo), allow notifications for SecureVox, set battery use for SecureVox to "Unrestricted" or "No restrictions" (Samsung: Settings > Battery > Background usage limits, remove SecureVox from "Sleeping apps"; Xiaomi: Autostart on and
Battery saver "No restrictions"; Oppo/Vivo/Realme: allow background activity and auto-launch). Progress is saved after every chunk, so opening the app or tapping retry continues from where it stopped. See https://dontkillmyapp.com for per-phone steps (an external reference, not used by the app).

## Replacing and cancelling a request (generation)

Every job row has a generation. A new request for a recording that already has a job (re-transcribing with another model or language, a retry after Cancel) replaces the row with a higher generation, asks a running decoder for that recording
to stop, and (Instant) uses unique work per recording with REPLACE. A worker stands down at start when its row is gone or belongs to a newer generation; every write it makes (checkpoint and segments in one transaction, pause, state, restart, trim, finish)
is conditional on its own generation, so an old request can never save into, pause, wipe or delete a newer job, and the new request is never dropped. Tests run against real SQLite (Robolectric), including the Room 5 to 6 migration on a database file.

## Decoder choices measured on a Mac (retries, 15 s chunks, dot-product kernel)

See `tools/lang-bench/background-decoding-results.md` (harness `tools/lang-bench/background_decoding.py`). Outcomes: retries stay on by default (off costs Hindi accuracy); 15 s chunks stay off (cost English accuracy);
the dot-product build changes the transcript of 0 to 6 of 40 clips and costs up to 2.2 WER points for the compact Hindi base model (significant) and nothing detectable for English Tiny and Base, so it stays in the APK with a
build switch (`-PdotprodEnabled=false`) that ships the baseline only. That speed-against-two-points choice for Hindi is the owner's.
