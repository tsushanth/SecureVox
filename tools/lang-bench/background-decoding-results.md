# Background-mode decoder choices: measured on a Mac (2026-11-28)

Question (review of PR #34, item M4): the background mode turned decoder retries off, offered 15 s chunks, and ships a second native
copy built with fp16 vector arithmetic and dot product. None of it had an accuracy measurement. This is that measurement, small and
honest about what it is. Harness: `background_decoding.py` (this folder); all numbers below are its output.

## Method

- whisper.cpp v1.7.2 (the app's vendored copy), CPU only (no Accelerate, BLAS or Metal), 4 threads, greedy `-bs 1` like the app.
  Two builds from the same source: baseline `-march=armv8-a+fp+simd` (fp32 accumulation, `FP16_VA = 0`) and dot-product
  `-march=armv8.2-a+fp16+dotprod` (`FP16_VA = 1`), the same flags as the two native copies in the APK. The Mac (Apple silicon) can run
  both, so the fp16 kernel IS exercised; what differs from a phone is the CPU and the compiler (Apple clang, not the NDK's).
- Models: the app's stock f16 Tiny, Base, Small (SHA-256 checked against the app's pinned digests) and the Collabora Hindi tiny and base
  q5_1 conversions from `hindi-eval` (the compact Hindi model is one of them). Not run: the compact model as f16 (not on disk), so the fp16
  kernel is exercised through the stock f16 models and through the q5_1 models' fp16 parts only.
- Audio: Mozilla Common Voice 17.0 test clips (CC0): 40 Hindi and 40 English read sentences (12 for Small), 3 to 10 s each; "noisy" is the same
  clips with white noise at 10 dB SNR. "Long" files join the clips (0.3 s of silence between) into 9 files of about 1 minute (8.7 minutes in total)
  and are cut and stitched exactly like `TranscriptionWorker`: 30 s or 15 s chunks, 1 s overlap, a segment that starts inside the overlap of a
  later chunk is dropped. Note this is not natural speech: no pauses to cut at, so a chunk boundary often lands inside a word.
- Scoring: the normaliser of the Hindi evaluation (NFC, no zero-width marks, punctuation to space), word error rate, 95% percentile bootstrap over
  clips (files for the long audio), 2000 resamples; "x minus y" is a paired bootstrap difference. "Loops" counts hypotheses with a 4-word
  sequence repeated three times. CPU seconds are process CPU time (one process at a time).
- Not done: any phone; real meetings or calls; the Hindi evaluation's VAD gate; Small on more than 12 clips; speaker or conversational Hindi.

## Findings

1. **Retries (temperature fallback).** On short clean clips they change nothing (identical text on 159 of 160 clean clip pairs, difference 0.0).
   They matter on long and noisy Hindi: for the compact Hindi tiny model on 8.7 minutes of long audio, retries off is **18.2 WER points worse
   [4.1, 34.3]** (71.2 against 53.0), with 4 repetition loops against 1; for the compact base model 7.3 worse [-1.4, 16.6] with 7 loops against 1;
   on noisy short Hindi clips 13.7 [0.0, 51.4] and 18.5 [0.0, 58.6] worse. English is unaffected (difference 0.1 on long audio, -0.9 to 1.2 on noisy clips,
   all intervals contain 0). So retries off is a real accuracy loss for Hindi. **The default is therefore retries ON** (they stay a Settings switch).
   Cost: with retries on, CPU time for the 8.7 minutes of Hindi was 2.3x (tiny) and 1.6x (base) the time with them off (36 and 22 fallbacks); English 1.0x.
   The probe clip is too clean to trigger them, so the probe-based estimate for Hindi is multiplied by 2.3 when retries are on (`HINDI_RETRY_COST_FACTOR`).
   The Pixel report measured about 3.9x on one Hindi clip; not measured on a phone here.
2. **A capped retry (at most 3 attempts, `-tpi 0.4`)** looked like the better trade for Hindi: tiny 51.8 [39.6, 64.8] against 53.0 for full retries (difference -1.2
   [-18.8, 12.6]), base 46.6 against 51.9 (-5.3 [-16.5, 4.6]), at 1.6x and 1.3x the CPU time of retries off instead of 2.3x and 1.6x. English unchanged. The intervals are
   wide (9 files), so it is NOT shipped as a default; it is the first thing to evaluate on real recordings.
3. **15 s chunks** are worse in English: tiny +7.2 [0.8, 14.3], base +12.3 [6.1, 17.7] (both retries off), +8.8 [2.2, 15.3] for tiny with retries on; for Hindi the difference is not
   distinguishable from 0 (intervals of 25 to 60 points). Blind cuts every 15 s land inside words; the Hindi evaluation's advice (VAD-cut 5 to 15 s chunks) is a different thing and is not
   what this switch does. **15 s chunks stay off by default**, and the switch description says accuracy is lower.
4. **fp16 vector arithmetic (the dot-product build) against the baseline.** The transcripts are not identical: 2 of 40 differ for English Tiny, 0 of 40 for English Base, 1 of 12 for Small, 3 of 40 for
   the compact Hindi tiny, 6 of 40 for the compact Hindi base. WER difference (dot-product minus baseline): English tiny +0.3 [0.0, 0.9], Small +1.8 [0.0, 5.6] (12 clips), Hindi tiny +0.7 [0.0, 2.3],
   **Hindi base +2.2 [0.4, 5.1] (the only interval that excludes 0)**. No loops, no empty outputs. So the faster build costs a small amount of accuracy for Hindi on this evidence, nothing detectable
   for English Tiny and Base. It stays in the APK (25 to 30% faster encoding in the Pixel report) behind a build switch, `-PdotprodEnabled=false`, that ships the baseline only, and the choice between
   speed and about two WER points for Hindi is the owner's.

## Tables

### Retries on vs off (baseline build, greedy, 4 threads)

| model | clips | WER retries on | WER retries off | off minus on | loops on/off | empty on/off | fallbacks on | identical text |
|---|---|---|---|---|---|---|---|---|
| base (en) | 40 | 32.4 [25.8, 39.5] | 32.4 [25.8, 39.5] | 0.0 [0.0, 0.0] | 0/0 | 0/0 | 3 | 40/40 |
| base (en_noisy) | 40 | 53.7 [43.3, 65.0] | 54.9 [44.4, 66.1] | 1.2 [-1.0, 3.4] | 0/0 | 0/0 | 14 | 34/40 |
| hi-base-q5 (hi) | 40 | 20.7 [15.1, 26.6] | 20.7 [15.1, 26.6] | 0.0 [0.0, 0.0] | 0/0 | 0/0 | 0 | 40/40 |
| hi-base-q5 (hi_noisy) | 40 | 41.0 [25.2, 64.9] | 59.4 [28.1, 109.7] | 18.5 [0.0, 58.6] | 1/2 | 0/0 | 4 | 39/40 |
| hi-tiny-q5 (hi) | 40 | 26.6 [20.5, 32.8] | 26.6 [20.5, 32.8] | 0.0 [0.0, 0.0] | 0/0 | 0/0 | 0 | 40/40 |
| hi-tiny-q5 (hi_noisy) | 40 | 36.5 [28.2, 45.9] | 50.2 [28.6, 92.6] | 13.7 [0.0, 51.4] | 0/1 | 0/0 | 4 | 39/40 |
| tiny (en) | 40 | 38.1 [29.6, 46.3] | 38.1 [29.6, 46.3] | 0.0 [0.0, 0.0] | 0/0 | 0/0 | 3 | 39/40 |
| tiny (en_noisy) | 40 | 66.4 [53.5, 78.5] | 65.5 [52.6, 77.7] | -0.9 [-4.9, 2.6] | 0/0 | 0/0 | 30 | 28/40 |

### Chunk length (long files cut and stitched like the worker does)

| model | files / min | 30 s retries on | 30 s retries off | 15 s retries off | 15 s minus 30 s (both off) | loops 30on/30off/15off |
|---|---|---|---|---|---|---|
| base (en) | 9 / 8.6 | 30.8 [22.2, 38.0] | 31.2 [22.4, 38.4] | 43.5 [36.8, 49.4] | 12.3 [6.1, 17.7] | 0/0/0 |
| hi-base-q5 (hi) | 9 / 8.7 | 51.9 [43.0, 61.3] | 59.2 [47.8, 71.6] | 59.5 [52.0, 67.1] | 0.3 [-12.4, 10.8] | 1/7/1 |
| hi-tiny-q5 (hi) | 9 / 8.7 | 53.0 [39.9, 67.5] | 71.2 [46.1, 97.9] | 67.5 [51.8, 84.3] | -3.7 [-37.2, 29.3] | 1/4/2 |
| tiny (en) | 9 / 8.6 | 41.8 [33.3, 50.0] | 41.9 [33.5, 50.1] | 49.0 [40.2, 55.8] | 7.1 [0.8, 13.7] | 0/0/0 |

### Retries on / off / capped (at most 3 attempts: `-tpi 0.4`) and chunk length, with CPU time

| model | variant | WER | loops | fallbacks | CPU s | minus 30 s retries on |
|---|---|---|---|---|---|---|
| hi-base-q5 (hi), 8.7 min | 30s on | 51.9 [43.0, 61.3] | 1 | 22 | 324.7 | - |
| hi-base-q5 (hi), 8.7 min | 30s off | 59.2 [47.8, 71.6] | 7 | 0 | 198.8 | 7.3 [-1.4, 16.6] |
| hi-base-q5 (hi), 8.7 min | 30s capped | 46.6 [35.9, 60.2] | 1 | 11 | 254.2 | -5.3 [-16.5, 4.6] |
| hi-base-q5 (hi), 8.7 min | 15s on | 56.7 [50.5, 62.7] | 0 | 1 | 191.8 | 4.8 [-8.1, 16.6] |
| hi-base-q5 (hi), 8.7 min | 15s off | 59.5 [52.0, 67.1] | 1 | 0 | 192.6 | 7.6 [-6.8, 20.0] |
| hi-base-q5 (hi), 8.7 min | 15s capped | 56.7 [50.5, 62.7] | 0 | 1 | 192.3 | 4.8 [-8.1, 16.6] |
| hi-tiny-q5 (hi), 8.7 min | 30s on | 53.0 [39.9, 67.5] | 1 | 36 | 212.0 | - |
| hi-tiny-q5 (hi), 8.7 min | 30s off | 71.2 [46.1, 97.9] | 4 | 0 | 91.0 | 18.2 [4.1, 34.3] |
| hi-tiny-q5 (hi), 8.7 min | 30s capped | 51.8 [39.6, 64.8] | 0 | 18 | 146.3 | -1.2 [-18.8, 12.6] |
| hi-tiny-q5 (hi), 8.7 min | 15s on | 60.2 [49.5, 70.8] | 1 | 8 | 119.5 | 7.2 [-9.4, 22.2] |
| hi-tiny-q5 (hi), 8.7 min | 15s off | 67.5 [51.8, 84.3] | 2 | 0 | 94.1 | 14.5 [-7.0, 36.5] |
| hi-tiny-q5 (hi), 8.7 min | 15s capped | 61.1 [50.2, 71.4] | 1 | 5 | 108.9 | 8.2 [-9.1, 23.4] |
| tiny (en), 8.6 min | 30s on | 41.8 [33.3, 50.0] | 0 | 6 | 88.0 | - |
| tiny (en), 8.6 min | 30s off | 41.9 [33.5, 50.1] | 0 | 0 | 86.9 | 0.1 [-0.4, 0.8] |
| tiny (en), 8.6 min | 30s capped | 42.0 [33.6, 50.2] | 0 | 9 | 90.1 | 0.3 [-0.4, 1.1] |
| tiny (en), 8.6 min | 15s on | 50.5 [41.2, 58.3] | 0 | 10 | 119.1 | 8.8 [2.2, 15.3] |
| tiny (en), 8.6 min | 15s off | 49.0 [40.2, 55.8] | 0 | 0 | 115.3 | 7.2 [0.8, 14.3] |
| tiny (en), 8.6 min | 15s capped | 51.2 [41.9, 59.0] | 0 | 11 | 110.9 | 9.4 [2.6, 16.2] |

### Baseline build vs dot-product build (fp16 vector arithmetic), same clips

| model | retries | clips | WER baseline | WER dot-product | dot minus baseline | identical text | loops b/d |
|---|---|---|---|---|---|---|---|
| base (en) | retries off | 40 | 32.4 [25.8, 39.5] | 32.4 [25.8, 39.5] | 0.0 [0.0, 0.0] | 40/40 | 0/0 |
| hi-base-q5 (hi) | retries off | 40 | 20.7 [15.1, 26.6] | 22.9 [16.9, 29.1] | 2.2 [0.4, 5.1] | 34/40 | 0/0 |
| hi-tiny-q5 (hi) | retries off | 40 | 26.6 [20.5, 32.8] | 27.3 [20.7, 34.1] | 0.7 [0.0, 2.3] | 37/40 | 0/0 |
| hi-tiny-q5 (hi) | retries on | 40 | 26.6 [20.5, 32.8] | 27.3 [20.7, 34.1] | 0.7 [0.0, 2.3] | 37/40 | 0/0 |
| small (en) | retries off | 12 | 11.6 [4.2, 20.2] | 13.4 [6.0, 21.7] | 1.8 [0.0, 5.6] | 11/12 | 0/0 |
| tiny (en) | retries off | 40 | 38.1 [29.6, 46.3] | 38.3 [30.0, 46.4] | 0.3 [0.0, 0.9] | 38/40 | 0/0 |
| tiny (en) | retries on | 40 | 38.1 [29.6, 46.3] | 38.3 [30.0, 46.4] | 0.3 [0.0, 0.9] | 38/40 | 0/0 |
