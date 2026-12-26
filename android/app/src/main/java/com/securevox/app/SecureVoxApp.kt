package com.securevox.app

import android.app.Application
import com.kreativekoala.ratingkit.RatingKit
import com.securevox.app.util.funnel.RatingFunnelAdapter
import com.securevox.app.util.funnel.toFunnelEvent
import com.securevox.app.util.funnel.funnel
import java.time.ZoneId
import com.securevox.app.data.DurationRepair
import com.securevox.app.data.LegacySettings
import com.securevox.app.data.local.SecureVoxDatabase
import com.securevox.app.presentation.settings.dataStore
import com.securevox.app.tts.ReadAloudManager
import com.securevox.app.util.CrashLogger
import com.securevox.app.util.FailureReporter
import com.securevox.app.util.funnel.FunnelHolder
import com.securevox.app.util.funnel.FunnelLedger
import com.securevox.app.util.funnel.PrefsLedgerStore
import com.securevox.app.whisper.ModelManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class SecureVoxApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** When this process began: job rows last touched before it belong to a process that is gone. */
    private val processStartMs = System.currentTimeMillis()

    val database: SecureVoxDatabase by lazy {
        SecureVoxDatabase.getInstance(this)
    }

    val modelManager: ModelManager by lazy {
        ModelManager(this)
    }

    val readAloudManager: ReadAloudManager by lazy {
        ReadAloudManager.get(this)
    }

    override fun onCreate() {
        super.onCreate()
        // Device facts on every UserSignalKit answer and counter (robot filtering, owner 2026-12-25). Evaluated on the sender's thread.
        com.kreativekoala.usersignal.WireExtras.supplier = { com.kreativekoala.ratingkit.DeviceTags.fields(this) }
        instance = this
        com.securevox.app.speed.AppForeground.register(this)
        // On-phone usage ledger (Tier A): counts of setup and usage steps, shown under Settings > On this phone.
        // The ledger is local only: it leaves the phone only if the user attaches it to a problem report. Selected step names
        // (owner 2026-12-26: metrics go to the server, content stays local) are also sent as id-free daily counters
        // through RatingCounters (StepCounters.kt): counts and step names only, no dates per install, no ids, no content.
        FunnelHolder.install(FunnelLedger(PrefsLedgerStore(this), System::currentTimeMillis), com.securevox.app.feedback.StepCounters::onStep)
        // Central crash + handled-failure reporting (diagnostics only, never user content). Opt-in: nothing is
        // sent until the user turns it on (card after the first transcription, or Settings). Installed first so the local CrashLogger below chains to it. The key identifies this
        // app to the reporter Worker: it ships in the app like the other apps' keys, an identifier not a secret.
        val versionName = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "unknown" } catch (_: Exception) { "unknown" }
        FailureReporter.init(this, "securevox", REPORTER_KEY, versionName)
        // Local-only failure visibility: no backend, no crash-reporting SDK. Logs uncaught
        // exceptions to a private on-disk file the user can attach via Settings > Report a
        // Problem. Chains to the previous default handler so normal OS crash behavior continues.
        CrashLogger.install(this)
        RatingKit.init(this, appId = "securevox", config = com.securevox.app.presentation.components.RatingAsk.CONFIG)
        // "Enjoying SecureVox?" (RatingKit-Android :enjoy). Only if the person answers, it posts yes/no, the reasons and any
        // text typed after No, app version, locale, placement, last action and a recent error code to kreativekoala.llc/api/feedback
        // (HttpSink, owner 2026-12-24); no ID, never audio or transcripts. It never decides whether Play's review card shows, and never shows in a session where that card was requested.
        com.kreativekoala.enjoy.Enjoy.init(this, com.kreativekoala.enjoy.Enjoy.Config(appName = "SecureVox"))
        // Whether the review ask is ever reached, counted in the on-phone ledger (see RatingSeam.kt).
        val ratingSeam = RatingFunnelAdapter(funnel(), System::currentTimeMillis, ZoneId.systemDefault())
        // The same events also go out as id-free daily counters (app_lifecycle.prompt_counters, family pulse; privacy policy
        // "Anonymous Daily Counts", from 1.7.10). No ID, no version, no content; debug builds and Test Lab send nothing.
        com.securevox.app.feedback.RatingCounters.init(this)
        RatingKit.setEventListener { event ->
            event.toFunnelEvent()?.let(ratingSeam::onEvent)
            com.securevox.app.feedback.RatingCounters.onRating(event)
        }
        // First open and first finished transcription as two once-per-install, id-free counters (Activation.kt, dashboard row 26).
        com.securevox.app.feedback.Activation.start(this)
        appScope.launch { runCatching { DurationRepair.runOnce(this@SecureVoxApp) } }
        // Drop values left by settings that were shown but never did anything (Recycle Bin, Auto-Delete Audio).
        appScope.launch { runCatching { LegacySettings.purge(dataStore) } }
        // The earlier speed choice and "Live captions" switch become the one captions switch (once; a restored phone does it again).
        appScope.launch { runCatching { com.securevox.app.speed.LiveCaptionsSetting.ensureMigrated(this@SecureVoxApp) } }
        // A transcription job a dead process left "running" is shown as paused until WorkManager runs it again from its checkpoint.
        appScope.launch { runCatching { com.securevox.app.speed.JobStore(this@SecureVoxApp).recoverAfterProcessDeath(processStartMs) } }
    }

    companion object {
        private const val REPORTER_KEY = "afr_451d4d145abb3eca7c741cccd9000c6c"

        lateinit var instance: SecureVoxApp
            private set
    }
}
