package com.securevox.app.update

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import com.securevox.app.BuildConfig
import com.securevox.app.util.funnel.Step
import com.securevox.app.util.funnel.funnel

/**
 * Offers the Google Play in-app update (FLEXIBLE: downloads in the background, then asks to restart).
 *
 * Call [onResume] / [onPause] / [onDestroy] from the activity, route the launcher result to [onFlowResult],
 * and show "Update ready" when [onDownloaded] fires. Every failure (no Play, no network, a Play error) is
 * swallowed and logged: this class must never crash or block the app. Only works for builds installed from Play.
 */
class InAppUpdater(
    private val activity: Activity,
    private val launcher: ActivityResultLauncher<IntentSenderRequest>,
    private val canInterrupt: () -> Boolean,
    private val onDownloaded: () -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        private const val TAG = "InAppUpdater"
        private const val PREFS = "securevox_inapp_update"
        private const val KEY_LAST_VERSION = "last_prompted_version"
        private const val KEY_LAST_AT = "last_prompted_at"
        private const val KEY_ACCEPTED_VERSION = "accepted_version"

        /**
         * The full-screen IMMEDIATE flow is off. Flip only to use it for updates Play marks priority >= [UpdatePromptPolicy.IMMEDIATE_PRIORITY]
         * (set per release through the Play Developer API); everything else stays FLEXIBLE.
         */
        const val ALLOW_IMMEDIATE = false

        /** True when this install came from Google Play (in-app updates do not work otherwise). */
        fun installedFromPlay(context: Context): Boolean = try {
            val installer = if (Build.VERSION.SDK_INT >= 30) {
                context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getInstallerPackageName(context.packageName)
            }
            installer == UpdatePromptPolicy.PLAY_INSTALLER
        } catch (e: PackageManager.NameNotFoundException) {
            false
        } catch (e: Exception) {
            false
        }
    }

    private val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private var manager: AppUpdateManager? = null
    private var listener: InstallStateUpdatedListener? = null

    fun onResume() {
        try {
            reportCompletedIfNeeded()
            if (!installedFromPlay(activity)) return
            val m = manager ?: AppUpdateManagerFactory.create(activity).also { manager = it }
            m.appUpdateInfo
                .addOnSuccessListener { info ->
                    try { handleInfo(m, info) } catch (e: Exception) { Log.w(TAG, "update check failed", e) }
                }
                .addOnFailureListener { e -> Log.w(TAG, "update info unavailable", e) }
        } catch (e: Exception) {
            Log.w(TAG, "update check failed", e)
        }
    }

    private fun handleInfo(m: AppUpdateManager, info: AppUpdateInfo) {
        // A download started earlier (this launch or an earlier one) already finished: offer the restart again.
        if (info.installStatus() == InstallStatus.DOWNLOADED) {
            onDownloaded()
            return
        }
        // A download is still running: listen so the restart offer appears when it ends.
        if (info.installStatus() == InstallStatus.DOWNLOADING || info.installStatus() == InstallStatus.PENDING) {
            registerListener(m)
            return
        }
        // An IMMEDIATE update the user already accepted was interrupted: Play asks us to resume it.
        if (ALLOW_IMMEDIATE && info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) {
            startFlow(m, info, AppUpdateType.IMMEDIATE)
            return
        }

        val immediate = ALLOW_IMMEDIATE &&
            info.updatePriority() >= UpdatePromptPolicy.IMMEDIATE_PRIORITY &&
            info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)
        val type = if (immediate) AppUpdateType.IMMEDIATE else AppUpdateType.FLEXIBLE
        val now = clock()
        val ok = UpdatePromptPolicy.shouldPrompt(
            installerIsPlay = true,
            updateAvailable = info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE,
            flexibleAllowed = info.isUpdateTypeAllowed(type),
            stalenessDays = info.clientVersionStalenessDays(),
            versionCode = info.availableVersionCode(),
            lastPromptedVersion = prefs.getInt(KEY_LAST_VERSION, 0),
            lastPromptedAtMillis = prefs.getLong(KEY_LAST_AT, 0L),
            nowMillis = now,
            canInterrupt = canInterrupt(),
        )
        if (!ok) return

        if (type == AppUpdateType.FLEXIBLE) registerListener(m)
        if (startFlow(m, info, type)) {
            prefs.edit().putInt(KEY_LAST_VERSION, info.availableVersionCode()).putLong(KEY_LAST_AT, now)
                .putInt(KEY_ACCEPTED_VERSION, 0).apply()
            funnel().step(Step.UPDATE_PROMPT_SHOWN)
        } else {
            unregisterListener()
        }
    }

    private fun startFlow(m: AppUpdateManager, info: AppUpdateInfo, type: Int): Boolean = try {
        m.startUpdateFlowForResult(info, launcher, AppUpdateOptions.newBuilder(type).build())
    } catch (e: Exception) {
        Log.w(TAG, "could not start update flow", e)
        false
    }

    /** The Play dialog closed. RESULT_OK means the person accepted; a cancel is remembered by the 7 day wait. */
    fun onFlowResult(resultCode: Int) {
        try {
            if (resultCode == Activity.RESULT_OK) {
                funnel().step(Step.UPDATE_ACCEPTED)
                prefs.edit().putInt(KEY_ACCEPTED_VERSION, prefs.getInt(KEY_LAST_VERSION, 0)).apply()
            } else {
                Log.i(TAG, "update flow ended without accept, resultCode=$resultCode")
            }
        } catch (e: Exception) {
            Log.w(TAG, "update result handling failed", e)
        }
    }

    /** Installs the downloaded update and restarts the app. */
    fun completeUpdate() {
        try {
            manager?.completeUpdate()
        } catch (e: Exception) {
            Log.w(TAG, "completeUpdate failed", e)
        }
    }

    private fun registerListener(m: AppUpdateManager) {
        if (listener != null) return
        val l = InstallStateUpdatedListener { state ->
            try {
                if (state.installStatus() == InstallStatus.DOWNLOADED) {
                    funnel().step(Step.UPDATE_DOWNLOADED)
                    onDownloaded()
                    unregisterListener()
                }
            } catch (e: Exception) {
                Log.w(TAG, "install state handling failed", e)
            }
        }
        listener = l
        try { m.registerListener(l) } catch (e: Exception) { Log.w(TAG, "registerListener failed", e); listener = null }
    }

    private fun unregisterListener() {
        val l = listener ?: return
        listener = null
        try { manager?.unregisterListener(l) } catch (e: Exception) { Log.w(TAG, "unregisterListener failed", e) }
    }

    /** Counts "completed" once, the first time the app runs at or above the version the person accepted. */
    private fun reportCompletedIfNeeded() {
        val accepted = prefs.getInt(KEY_ACCEPTED_VERSION, 0)
        if (accepted > 0 && BuildConfig.VERSION_CODE >= accepted) {
            funnel().step(Step.UPDATE_COMPLETED)
            prefs.edit().putInt(KEY_ACCEPTED_VERSION, 0).apply()
        }
    }

    fun onPause() = unregisterListener()

    fun onDestroy() = unregisterListener()
}
