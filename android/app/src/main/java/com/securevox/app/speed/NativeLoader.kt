package com.securevox.app.speed

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileInputStream

/**
 * Loads the speech library: the dot-product build when the phone provably supports it, else the baseline. Everything
 * decided here is explained in [NativeVariant]; the pure parts are in NativeVariant.kt and unit tested.
 */
object NativeLoader {
    private const val TAG = "NativeLoader"
    private const val PREFS = SpeedFiles.SPEED
    private const val KEY_IN_FLIGHT = "native_dotprod_in_flight"
    private const val KEY_CRASHES = "native_dotprod_crashes"
    private const val KEY_PROVEN = "native_dotprod_proven"
    private const val KEY_DISABLED = "native_dotprod_disabled"
    private const val KEY_DISABLED_AT = "native_dotprod_disabled_at"
    private const val KEY_DISABLED_VERSION = "native_dotprod_disabled_version"

    @Volatile
    private var loaded: NativeVariant? = null
    @Volatile
    private var guard: VariantGuard? = null

    /** The variant in use, or null before the first load. */
    val variant: NativeVariant? get() = loaded

    @Synchronized
    fun ensureLoaded(context: Context): NativeVariant {
        loaded?.let { return it }
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val version = try {
            androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(app.packageManager.getPackageInfo(app.packageName, 0)).toInt()
        } catch (e: Exception) { 0 }
        // Every write that guards native code is commit(): it must be on disk before the code runs, because a SIGILL gives no second chance.
        val g = VariantGuard(object : VariantGuardStore {
            override var inFlight: Boolean
                get() = prefs.getBoolean(KEY_IN_FLIGHT, false)
                set(v) { prefs.edit().putBoolean(KEY_IN_FLIGHT, v).commit() }
            override var crashes: Int
                get() = prefs.getInt(KEY_CRASHES, 0)
                set(v) { prefs.edit().putInt(KEY_CRASHES, v).commit() }
            override var proven: Boolean
                get() = prefs.getBoolean(KEY_PROVEN, false)
                set(v) { prefs.edit().putBoolean(KEY_PROVEN, v).commit() }
            override var disabled: Boolean
                get() = prefs.getBoolean(KEY_DISABLED, false)
                set(v) { prefs.edit().putBoolean(KEY_DISABLED, v).commit() }
            override var disabledAtMs: Long
                get() = prefs.getLong(KEY_DISABLED_AT, 0L)
                set(v) { prefs.edit().putLong(KEY_DISABLED_AT, v).commit() }
            override var disabledVersion: Int
                get() = prefs.getInt(KEY_DISABLED_VERSION, 0)
                set(v) { prefs.edit().putInt(KEY_DISABLED_VERSION, v).commit() }
        }, appVersion = version)
        g.recoverAtStart()
        guard = g

        val wanted = NativeVariantSelector.select(
            // A 32-bit process on a 64-bit phone (some Go builds) reports an arm64 ABI first but cannot load an arm64 library, and
            // /proc/self/auxv has 8-byte entries there: only a 64-bit process may even look.
            primaryAbi = if (android.os.Process.is64Bit()) Build.SUPPORTED_ABIS.firstOrNull() else null,
            dotprodSupported = android.os.Process.is64Bit() && dotprodSupported(),
            guardAllows = g.allowed && com.securevox.app.BuildConfig.DOTPROD_ENABLED
        )
        if (wanted == NativeVariant.DOTPROD) {
            try {
                // The library's static initialisers run here: guarded like any other native code of this build.
                g.run { System.loadLibrary(NativeVariant.DOTPROD.libName) }
                loaded = NativeVariant.DOTPROD
                Log.i(TAG, "Loaded ${NativeVariant.DOTPROD.libName}")
                return NativeVariant.DOTPROD
            } catch (e: UnsatisfiedLinkError) {
                // Not a crash (the process is alive): nothing is counted, and the baseline loads.
                Log.w(TAG, "Dot-product build unavailable, using the baseline", e)
            }
        }
        System.loadLibrary(NativeVariant.BASELINE.libName)
        loaded = NativeVariant.BASELINE
        Log.i(TAG, "Loaded ${NativeVariant.BASELINE.libName}")
        return NativeVariant.BASELINE
    }

    /**
     * Runs native code (model load, decode) with the crash guard armed when the dot-product build is the one loaded and has not
     * yet proven itself. The baseline build needs no guard.
     */
    fun <T> guardedNative(block: () -> T): T {
        val g = guard
        return if (loaded == NativeVariant.DOTPROD && g != null) g.run(block) else block()
    }

    /** Call after a whole chunk was transcribed without the process dying: the loaded build is proven on this phone. */
    fun markRunSucceeded() {
        if (loaded == NativeVariant.DOTPROD) guard?.markProven()
    }

    private fun dotprodSupported(): Boolean {
        val hwcap = try {
            FileInputStream("/proc/self/auxv").use { CpuFeatures.hwcapFromAuxv(it.readBytes()) }
        } catch (e: Exception) { null }
        val cpuinfo = try {
            CpuFeatures.cpuinfoFeatureSets(File("/proc/cpuinfo").readText())
        } catch (e: Exception) { null }
        return CpuFeatures.hasDotprod(hwcap, cpuinfo)
    }

    /** Identifies the native build for the probe cache key and the Settings line. */
    fun engineId(): String = (loaded ?: NativeVariant.BASELINE).id + "-1.7.2"
}
