package com.securevox.app.background

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.securevox.app.R

/** The Android side of [OemBackground]: reads the phone, builds and launches the intents, remembers the one-time prompt. */
object BackgroundGuide {
    private const val TAG = "BackgroundGuide"
    private const val PREFS = "securevox_prefs"
    private const val KEY_PROMPTED = "background_guide_prompted"

    val family: OemFamily get() = OemBackground.family(Build.MANUFACTURER, Build.BRAND)

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return runCatching { pm.isIgnoringBatteryOptimizations(context.packageName) }.getOrDefault(false)
    }

    /** True once, after the first transcription is queued, on a maker that stops background apps. Marks it asked. */
    fun takePrompt(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val show = OemBackground.shouldPrompt(family, isIgnoringBatteryOptimizations(context), prefs.getBoolean(KEY_PROMPTED, false))
        if (show) prefs.edit().putBoolean(KEY_PROMPTED, true).apply()
        return show
    }

    fun toIntent(context: Context, spec: IntentSpec): Intent {
        val intent = if (spec.action != null) Intent(spec.action) else Intent()
        if (spec.pkg != null && spec.cls != null) intent.component = ComponentName(spec.pkg, spec.cls)
        if (spec.forThisApp) intent.data = Uri.fromParts("package", context.packageName, null)
        spec.stringExtras.forEach { (k, v) -> intent.putExtra(k, v) }
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Opens [spec]; false if this phone has no such screen or will not open it for us. OEM screens are tried by launching
     * rather than by a PackageManager lookup, which Android 11+ package visibility would hide without a <queries> list.
     */
    fun launch(context: Context, spec: IntentSpec): Boolean = try {
        context.startActivity(toIntent(context, spec))
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        Log.i(TAG, "Not allowed to open ${spec.cls ?: spec.action}")
        false
    } catch (e: RuntimeException) {
        Log.w(TAG, "Could not open ${spec.cls ?: spec.action}", e)
        false
    }

    fun openAutostart(context: Context): Opened = OemBackground.openAutostart(family) { launch(context, it) }
        .also { toastFor(context, it) }

    fun openBattery(context: Context): Opened = OemBackground.openBattery(
        family, context.packageName, context.getString(R.string.app_name)
    ) { launch(context, it) }.also { toastFor(context, it) }

    private fun toastFor(context: Context, opened: Opened) {
        val res = when (opened) {
            Opened.APP_INFO, Opened.SETTINGS -> R.string.bg_guide_fallback_toast
            Opened.NONE -> R.string.bg_guide_open_failed
            Opened.OEM_SCREEN, Opened.ANDROID_BATTERY_LIST -> return
        }
        Toast.makeText(context, res, Toast.LENGTH_LONG).show()
    }
}

/** Re-reads the battery optimization state each time the screen resumes (the user may have just changed it). */
@Composable
fun rememberIgnoringBatteryOptimizations(): Boolean {
    val context = LocalContext.current
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    var ignoring by remember { mutableStateOf(BackgroundGuide.isIgnoringBatteryOptimizations(context)) }
    DisposableEffect(owner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                ignoring = BackgroundGuide.isIgnoringBatteryOptimizations(context)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return ignoring
}

/**
 * The short guide: why transcription can stop on this phone, the maker's own steps, and buttons to the exact screens
 * (each with a fallback to the app's info page). Used by the one-time prompt and by Settings.
 */
@Composable
fun BackgroundGuideDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val family = BackgroundGuide.family
    val ignoring = rememberIgnoringBatteryOptimizations()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.bg_guide_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(stringResource(R.string.bg_guide_intro), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(family.stepsRes), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(if (ignoring) R.string.bg_guide_status_ok else R.string.bg_guide_status_restricted),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (ignoring) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (family.hasAutostart) {
                    OutlinedButton(onClick = { BackgroundGuide.openAutostart(context) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.bg_guide_open_autostart))
                    }
                }
                OutlinedButton(onClick = { BackgroundGuide.openBattery(context) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.bg_guide_open_battery))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
        }
    )
}
