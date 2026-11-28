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
    private const val PREFS = "securevox_prefs"
    private const val KEY_UNFINISHED = "native_dotprod_unfinished"
    private const val KEY_DISABLED = "native_dotprod_disabled"

    @Volatile
    private var loaded: NativeVariant? = null
    private var guard: VariantGuard? = null

    /** The variant in use, or null before the first load. */
    val variant: NativeVariant? get() = loaded

    @Synchronized
    fun ensureLoaded(context: Context): NativeVariant {
        loaded?.let { return it }
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val g = VariantGuard(object : VariantGuardStore {
            override var unfinishedAttempts: Int
                get() = prefs.getInt(KEY_UNFINISHED, 0)
                set(v) { prefs.edit().putInt(KEY_UNFINISHED, v).commit() } // commit: it must be on disk before native code runs
            override var disabled: Boolean
                get() = prefs.getBoolean(KEY_DISABLED, false)
                set(v) { prefs.edit().putBoolean(KEY_DISABLED, v).commit() }
        })
        guard = g

        val wanted = NativeVariantSelector.select(
            primaryAbi = Build.SUPPORTED_ABIS.firstOrNull(),
            dotprodSupported = dotprodSupported(),
            guardAllows = g.allowed
        )
        if (wanted == NativeVariant.DOTPROD && g.beforeLoad()) {
            try {
                System.loadLibrary(NativeVariant.DOTPROD.libName)
                loaded = NativeVariant.DOTPROD
                Log.i(TAG, "Loaded ${NativeVariant.DOTPROD.libName}")
                return NativeVariant.DOTPROD
            } catch (e: UnsatisfiedLinkError) {
                Log.w(TAG, "Dot-product build unavailable, using the baseline", e)
                g.afterSuccess() // not a crash: nothing to count against it
            }
        }
        System.loadLibrary(NativeVariant.BASELINE.libName)
        loaded = NativeVariant.BASELINE
        Log.i(TAG, "Loaded ${NativeVariant.BASELINE.libName}")
        return NativeVariant.BASELINE
    }

    /** Call after any transcription has finished without the process dying: the loaded build is proven on this phone. */
    fun markRunSucceeded() {
        guard?.afterSuccess()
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
