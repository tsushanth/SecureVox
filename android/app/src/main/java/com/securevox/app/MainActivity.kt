package com.securevox.app

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.securevox.app.presentation.SecureVoxNavHost
import com.securevox.app.presentation.settings.ThemeMode
import com.securevox.app.presentation.settings.dataStore
import com.securevox.app.presentation.theme.SecureVoxTheme
import androidx.datastore.preferences.core.stringPreferencesKey
import com.kreativekoala.ratingkit.RatingKit
import com.securevox.app.util.funnel.FunnelHooks
import com.securevox.app.util.funnel.OpenSource
import com.securevox.app.util.funnel.funnel
import java.time.ZoneId
import kotlinx.coroutines.flow.map

class MainActivity : AppCompatActivity() {

    private var unlocked by mutableStateOf(false)
    private var stoppedAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        RatingKit.trackAppOpen(this)
        // "What kept you away?" after 14+ days away (asked once, dismissible; never over the lock screen).
        if (savedInstanceState == null) com.securevox.app.feedback.ExitFeedback.onColdStart(this)

        // The microphone permission is requested when the user taps Record (RecordingsScreen), with a reason.

        // A recreated activity (rotation, process death) re-delivers the launch intent;
        // only act on it the first time or a shared file would be imported twice.
        if (savedInstanceState == null) com.securevox.app.notify.NotifyCounters.onLaunchIntent(intent)
        if (savedInstanceState == null) IncomingActions.handle(intent)

        setContent {
            // Observe theme preference from DataStore
            val themeMode by dataStore.data
                .map { prefs ->
                    ThemeMode.fromString(prefs[stringPreferencesKey("theme_mode")])
                }
                .collectAsState(initial = ThemeMode.SYSTEM)

            // null until DataStore has answered, so nothing is shown that the lock might hide.
            val lockEnabled by dataStore.data
                .map { prefs -> prefs[AppLock.KEY_ENABLED] ?: false }
                .collectAsState(initial = null)

            LaunchedEffect(lockEnabled) {
                // Keeps recordings out of the recents screen and screenshots while the lock is on.
                if (lockEnabled == true) {
                    window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            SecureVoxTheme(themeMode = themeMode) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    when {
                        lockEnabled == null -> Unit
                        lockEnabled == true && !unlocked -> {
                            LaunchedEffect(Unit) { promptUnlock() }
                            LockScreen(onUnlock = ::promptUnlock)
                        }
                        else -> {
                            SecureVoxNavHost()
                            com.securevox.app.feedback.ExitFeedbackHost()
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        com.securevox.app.notify.NotifyCounters.onLaunchIntent(intent)
        IncomingActions.handle(intent)
    }

    override fun onResume() {
        super.onResume()
        com.securevox.app.feedback.ExitFeedback.onVisible(this, true)
    }

    override fun onPause() {
        com.securevox.app.feedback.ExitFeedback.onVisible(this, false)
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) stoppedAt = SystemClock.elapsedRealtime()
    }

    override fun onStart() {
        super.onStart()
        recordAppOpen()
        if (stoppedAt != 0L && SystemClock.elapsedRealtime() - stoppedAt > AppLock.RELOCK_AFTER_MS) {
            unlocked = false
        }
    }

    /** First open (and how it was opened) and the day 1 / 7 / 30 "came back" steps; see FunnelHooks. */
    private fun recordAppOpen() {
        val info = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull() ?: return
        val launchedAs = when (IncomingActions.pending.value) {
            is IncomingAction.ImportMedia -> OpenSource.SHARE
            IncomingAction.StartRecording -> OpenSource.TILE
            else -> OpenSource.LAUNCHER
        }
        FunnelHooks.onAppOpened(
            funnel(), info.firstInstallTime, info.lastUpdateTime, launchedAs, System.currentTimeMillis(), ZoneId.systemDefault()
        )
    }

    private fun promptUnlock() {
        AppLock.authenticate(this) { unlocked = true }
    }
}

@androidx.compose.runtime.Composable
private fun LockScreen(onUnlock: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            Icons.Default.Lock,
            contentDescription = null,
            modifier = Modifier.size(40.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.lock_title), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(24.dp))
        Button(onClick = onUnlock) { Text(stringResource(R.string.lock_unlock)) }
    }
}
