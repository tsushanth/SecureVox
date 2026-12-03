# PRE-RELEASE CHECKLIST

Main now holds the Hindi/Hinglish defaults (#33) and background transcription with the speed probe and the dot-product
native build (#34). Nothing from them has been released, and none of it has run on a phone. Do not bump the version or
upload to Play until every item below is done or consciously waived. The compact Hindi model stays off and is not part
of any release (`-PcompactHindiEnabled` is not set).

## Must be done before any release

1. **Real-phone test of the background service and the speed probe**, on a low or mid phone (Cortex-A53/A55 class,
   3 to 4 GB, Android 12 to 14) and on an A55-or-newer phone. A Pixel is not a low-end proxy. Cover: first-run language
   card, probe card and "Test speed now" (battery saver, warm phone, app left mid-probe), Background mode with the screen
   locked and the app swiped away, "only while charging", reboot mid-job, Cancel, a second request for the same note,
   notification permission denied, Android 15 foreground-service timeout, update from 1.6.1 (43) with real recordings
   (Room 5 to 6), a 3 GB phone with Hinglish + Base and live captions. Background design and the Play declaration draft: `docs/background-transcription.md`.
2. **Dot-product A/B.** Decode the same 10 Hindi and 10 English clips with the default build and with
   `-PdotprodEnabled=false`. Ship it on only if there is no SIGILL and the WER difference is about 2 points or less.
   Otherwise build with `-PdotprodEnabled=false`. That flag stops the library being loaded; it is still packaged
   (+1.9 MB).
3. **Play Console foreground service declaration** for `dataSync`: update the text for the background-note use and
   upload the screen recording. Expect a reviewer question (Android 15 steers dataSync towards transfers; fallback is
   `mediaProcessing` on 15+ and `dataSync` below). Nobody has submitted this.
3b. **Microphone foreground service** (branch `feat/microphone-foreground-service`, PR open, not part of #33 to #38):
   needs its own Play Console foreground service declaration for type `microphone` (description and demo video) before the
   release that contains `FOREGROUND_SERVICE_MICROPHONE`, and a real-phone check (Home, lock screen, wait, return, stop;
   notifications denied; Stop from the notification; swipe the app away mid-recording). Data safety form unchanged.
4. **Data safety and privacy copy.** No new network call, SDK or permission, so the form should not change. Do not add
   the drafted probe-diagnostics line: that upload is not built. Probe clips: cite Mozilla's dataset page in
   `assets/probe/README.txt`.
5. **Native review of the machine-translated strings** (29 locales, marked `needs native review`), Hindi first. This
   includes the `speed_short_chunks_sub` wording changed in the follow-up to #34.
6. **Instant notes can queue behind a long background job.** Instant work also takes the one-model gate
   (`ModelGate`), so a short note on a fast phone waits behind a multi-hour Background job. Decide and test on a device
   (let the short note skip the queue, or tell the user why it waits).
7. **The Instant/Background choice ignores the Hindi retry cost.** `SpeedAdvisor.modeFor` uses the raw probe speed; only
   the time estimate is multiplied by 2.3 for Hindi. A Hindi phone probed at 0.4 is really about 0.9 with retries on, so it
   is labelled Instant until the pace monitor switches it after two chunks. The 2.3 factor was measured on the compact
   Hindi models, not on the stock models that ship.

## Also known, not blocking

- Devanagari Hindi on stock models is POOR (Small 61.6 to 67.6% WER). Do not market it as good support.
- The Hinglish "Base is FAIR" tier was measured without timestamps; with the app's decoder it is not clearly better
  than Tiny. A label only.
- No aggregate probe or mode telemetry exists, so Instant vs Background mix cannot be seen after release.
- Version bump and release notes are a separate PR, as for 1.6.1 (43).
