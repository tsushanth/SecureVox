package com.securevox.app.background

import androidx.annotation.StringRes
import com.securevox.app.R

/**
 * What a phone maker does to apps in the background, and where its settings for that live. Pure rules, no Android
 * calls, so the choices are unit-tested.
 *
 * Why this exists: transcription runs in a WorkManager job promoted to a dataSync foreground service
 * (`TranscriptionWorker.setForeground`). Stock Android leaves a foreground service alone, but Xiaomi (MIUI/HyperOS),
 * Huawei/Honor, Oppo/Realme/OnePlus (ColorOS), Vivo and Samsung kill or freeze background apps on their own rules, and
 * Xiaomi also blocks WorkManager from restarting a killed job unless Autostart is on. A 1-star "Not working" review from a
 * Redmi phone (April 2026) is the case this answers.
 *
 * Play policy: the app does not declare REQUEST_IGNORE_BATTERY_OPTIMIZATIONS. Play allows that permission only when the
 * app's core function is in Android's acceptable use cases (developer.android.com/training/monitoring-device-state/doze-standby,
 * "Acceptable use cases for exemption"); user-started long work is meant to use a foreground service, which this app does.
 * So the app only opens settings screens (ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS needs no permission) and the user
 * changes the setting there.
 */
enum class OemFamily(
    @StringRes val stepsRes: Int,
    /** True when the maker has an Autostart / app launch switch separate from battery settings. */
    val hasAutostart: Boolean,
) {
    XIAOMI(R.string.bg_guide_steps_xiaomi, true),
    HUAWEI(R.string.bg_guide_steps_huawei, true),
    OPPO(R.string.bg_guide_steps_oppo, true),
    VIVO(R.string.bg_guide_steps_vivo, true),
    SAMSUNG(R.string.bg_guide_steps_samsung, false),
    OTHER(R.string.bg_guide_steps_other, false);

    /** Makers known (dontkillmyapp.com) to stop background apps beyond what stock Android does. */
    val killsBackgroundApps: Boolean get() = this != OTHER
}

/** An intent described as data, so the candidate lists can be tested on the JVM. Built into a real Intent by [BackgroundGuide]. */
data class IntentSpec(
    val action: String? = null,
    val pkg: String? = null,
    val cls: String? = null,
    /** "package:" URI for the app, when the screen is about one app. */
    val forThisApp: Boolean = false,
    val stringExtras: Map<String, String> = emptyMap(),
)

/** Which screen ended up open: the maker's own, Android's battery list, the app's info page, or nothing at all. */
enum class Opened { OEM_SCREEN, ANDROID_BATTERY_LIST, APP_INFO, SETTINGS, NONE }

object OemBackground {

    const val ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS = "android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS"
    const val ACTION_APPLICATION_DETAILS_SETTINGS = "android.settings.APPLICATION_DETAILS_SETTINGS"
    const val ACTION_SETTINGS = "android.settings.SETTINGS"

    /** Build.MANUFACTURER and Build.BRAND, in any case. Redmi and POCO report Xiaomi as maker; brand is checked too. */
    fun family(manufacturer: String?, brand: String?): OemFamily {
        val names = listOfNotNull(manufacturer, brand).map { it.trim().lowercase() }
        fun any(vararg keys: String) = names.any { n -> keys.any { n == it || n.startsWith(it) } }
        return when {
            any("xiaomi", "redmi", "poco", "blackshark") -> OemFamily.XIAOMI
            any("huawei", "honor") -> OemFamily.HUAWEI
            any("oppo", "realme", "oneplus") -> OemFamily.OPPO
            any("vivo", "iqoo") -> OemFamily.VIVO
            any("samsung") -> OemFamily.SAMSUNG
            else -> OemFamily.OTHER
        }
    }

    /**
     * The one-time prompt, shown after the first transcription is queued: only on a maker that kills background apps, only
     * while the app is still battery-optimized, and never twice. Everyone can still open the guide from Settings.
     */
    fun shouldPrompt(family: OemFamily, ignoringBatteryOptimizations: Boolean, alreadyPrompted: Boolean): Boolean =
        family.killsBackgroundApps && !ignoringBatteryOptimizations && !alreadyPrompted

    /** Autostart / app launch screens, most specific first. Activity names from dontkillmyapp.com and the OEMs' own apps. */
    fun autostartScreens(family: OemFamily): List<IntentSpec> = when (family) {
        OemFamily.XIAOMI -> listOf(
            IntentSpec(pkg = "com.miui.securitycenter", cls = "com.miui.permcenter.autostart.AutoStartManagementActivity"),
        )
        OemFamily.HUAWEI -> listOf(
            IntentSpec(pkg = "com.huawei.systemmanager", cls = "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            IntentSpec(pkg = "com.huawei.systemmanager", cls = "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"),
            IntentSpec(pkg = "com.huawei.systemmanager", cls = "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            IntentSpec(pkg = "com.hihonor.systemmanager", cls = "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        )
        OemFamily.OPPO -> listOf(
            IntentSpec(pkg = "com.coloros.safecenter", cls = "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            IntentSpec(pkg = "com.coloros.safecenter", cls = "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            IntentSpec(pkg = "com.oppo.safe", cls = "com.oppo.safe.permission.startup.StartupAppListActivity"),
            IntentSpec(pkg = "com.oneplus.security", cls = "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
        )
        OemFamily.VIVO -> listOf(
            IntentSpec(pkg = "com.vivo.permissionmanager", cls = "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            IntentSpec(pkg = "com.iqoo.secure", cls = "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
            IntentSpec(pkg = "com.iqoo.secure", cls = "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
        )
        OemFamily.SAMSUNG, OemFamily.OTHER -> emptyList()
    }

    /** The maker's own battery screen for this app, when it has one that stock Android's list does not cover. */
    fun oemBatteryScreens(family: OemFamily, packageName: String, appLabel: String): List<IntentSpec> = when (family) {
        // MIUI "Battery saver" for one app (No restrictions / Battery saver / Restrict background apps).
        OemFamily.XIAOMI -> listOf(
            IntentSpec(
                pkg = "com.miui.powerkeeper", cls = "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
                stringExtras = mapOf("package_name" to packageName, "package_label" to appLabel),
            ),
        )
        OemFamily.SAMSUNG -> listOf(
            IntentSpec(pkg = "com.samsung.android.lool", cls = "com.samsung.android.sm.battery.ui.BatteryActivity"),
            IntentSpec(pkg = "com.samsung.android.lool", cls = "com.samsung.android.sm.ui.battery.BatteryActivity"),
        )
        OemFamily.VIVO -> listOf(
            IntentSpec(pkg = "com.vivo.abe", cls = "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"),
        )
        OemFamily.HUAWEI, OemFamily.OPPO, OemFamily.OTHER -> emptyList()
    }

    /**
     * Last resorts. This app's info page comes first: it is about this one app and holds the battery choice on every
     * maker (Android 12+: App battery usage > Unrestricted; MIUI: Battery saver > No restrictions; older Android: a
     * Battery optimization link). Android's "Battery optimization" list is next (needs no permission, but the user has
     * to find the app in it), then the Settings app.
     */
    val appInfo = IntentSpec(action = ACTION_APPLICATION_DETAILS_SETTINGS, forThisApp = true)
    val androidBatteryList = IntentSpec(action = ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    val settings = IntentSpec(action = ACTION_SETTINGS)

    /**
     * Tries each screen in order and stops at the first that opens. [launch] returns false when the screen does not
     * exist or refuses to open (ActivityNotFoundException, SecurityException on a non-exported OEM activity).
     */
    fun openAutostart(family: OemFamily, launch: (IntentSpec) -> Boolean): Opened =
        openFirst(autostartScreens(family).map { it to Opened.OEM_SCREEN } + fallbacks(withBatteryList = false), launch)

    fun openBattery(family: OemFamily, packageName: String, appLabel: String, launch: (IntentSpec) -> Boolean): Opened =
        openFirst(
            oemBatteryScreens(family, packageName, appLabel).map { it to Opened.OEM_SCREEN } + fallbacks(withBatteryList = true),
            launch,
        )

    private fun fallbacks(withBatteryList: Boolean): List<Pair<IntentSpec, Opened>> =
        listOf(appInfo to Opened.APP_INFO) +
            (if (withBatteryList) listOf(androidBatteryList to Opened.ANDROID_BATTERY_LIST) else emptyList()) +
            listOf(settings to Opened.SETTINGS)

    private fun openFirst(candidates: List<Pair<IntentSpec, Opened>>, launch: (IntentSpec) -> Boolean): Opened {
        for ((spec, kind) in candidates) if (launch(spec)) return kind
        return Opened.NONE
    }
}
