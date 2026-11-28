package com.securevox.app.speed

/**
 * Which build of the native speech library to load.
 *
 * [BASELINE] is plain ARMv8.0 NEON and runs on every phone. [DOTPROD] is compiled with
 * `-march=armv8.2-a+fp16+dotprod`, which the compiler is free to use anywhere in the library, so running it on a CPU
 * without those instructions would crash with SIGILL. It is therefore loaded only when [NativeVariantSelector]
 * has positive proof the CPU has both features, and never again after it looks like it crashed (see [VariantGuard]).
 */
enum class NativeVariant(val libName: String, val id: String) {
    BASELINE("whisper_jni", "neon"),
    DOTPROD("whisper_jni_dotprod", "dotprod")
}

/** Reads CPU features from the two places Linux exposes them. Pure parsing so it can be unit tested with fixtures. */
object CpuFeatures {
    /** arm64 AT_HWCAP bits (arch/arm64/include/uapi/asm/hwcap.h): fphp is bit 9, asimdhp bit 10, asimddp bit 20. */
    const val HWCAP_CRC32 = 1L shl 7
    const val HWCAP_ATOMICS = 1L shl 8
    const val HWCAP_FPHP = 1L shl 9
    const val HWCAP_ASIMDHP = 1L shl 10
    const val HWCAP_ASIMDRDM = 1L shl 12
    const val HWCAP_ASIMDDP = 1L shl 20

    /**
     * Everything the dot-product build may use. `-march=armv8.2-a+fp16+dotprod` implies the whole of ARMv8.2 (and so ARMv8.1: LSE
     * atomics, rounding-doubling multiply, plus CRC32), and the compiler is free to use any of it anywhere in the library. Every core
     * that has dot product and half precision has these too, but checking is free and a SIGILL is not recoverable.
     */
    const val HWCAP_DOTPROD_BUILD = HWCAP_ASIMDDP or HWCAP_ASIMDHP or HWCAP_ATOMICS or HWCAP_ASIMDRDM or HWCAP_CRC32

    private const val AT_HWCAP = 16L

    /**
     * AT_HWCAP from the raw bytes of /proc/self/auxv (pairs of 64-bit little-endian words), or null if absent or not
     * a whole number of 16-byte entries. The kernel reports only features EVERY core has, which is what matters: ggml
     * threads can land on any core.
     */
    fun hwcapFromAuxv(bytes: ByteArray): Long? {
        if (bytes.size < 16) return null
        var i = 0
        while (i + 16 <= bytes.size) {
            val type = readLong(bytes, i)
            val value = readLong(bytes, i + 8)
            if (type == 0L) return null
            if (type == AT_HWCAP) return value
            i += 16
        }
        return null
    }

    private fun readLong(b: ByteArray, off: Int): Long {
        var v = 0L
        for (k in 7 downTo 0) v = (v shl 8) or (b[off + k].toLong() and 0xFF)
        return v
    }

    /** The feature words of every "Features" line (one per core) in /proc/cpuinfo text. */
    fun cpuinfoFeatureSets(text: String): List<Set<String>> =
        text.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("Features", ignoreCase = true) && it.contains(':') }
            .map { line -> line.substringAfter(':').trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet() }
            .toList()

    /** Both flags the DOTPROD build needs, named as /proc/cpuinfo spells them. */
    private val NEEDED = listOf("asimddp", "asimdhp", "atomics", "asimdrdm", "crc32")

    /**
     * True only when the evidence says every core has the dot-product and half-precision vector instructions.
     * [hwcap] and [cpuinfo] are each optional (a read can fail), but at least one must be present; whichever is
     * present must agree, and a core without the flags vetoes it.
     */
    fun hasDotprod(hwcap: Long?, cpuinfo: List<Set<String>>?): Boolean {
        val needHw = HWCAP_DOTPROD_BUILD
        val hwOk = hwcap?.let { it and needHw == needHw }
        val cpuOk = cpuinfo?.takeIf { it.isNotEmpty() }?.all { set -> NEEDED.all { it in set } }
        if (hwOk == null && cpuOk == null) return false
        return (hwOk ?: true) && (cpuOk ?: true)
    }
}

/** What the crash guard remembers between processes. Backed by SharedPreferences in the app; faked in tests. */
interface VariantGuardStore {
    /** A native run with the dot-product build was started and has not reported back (so the process may have died in it). */
    var inFlight: Boolean
    /** Runs found in flight when a later process started, since the build was last proven or re-enabled. */
    var crashes: Int
    /** A whole decode finished with this build on this phone: later deaths are no longer blamed on the build. */
    var proven: Boolean
    var disabled: Boolean
    var disabledAtMs: Long
    var disabledVersion: Int
}

/**
 * Crash-loop protection for the DOTPROD build. A SIGILL kills the process and cannot be caught, so the only defence is to
 * notice afterwards: before native code of the new build runs, [run] writes "in flight" to disk (synchronously, by the store);
 * when it returns or throws normally the process is alive and the marker is cleared. If the process dies inside it, the next
 * process finds the marker in [recoverAtStart] and counts ONE crash. [MAX_CRASHES] crashes before the build has ever finished a
 * decode switch it off.
 *
 * What it deliberately does not do: count launches. Opening the app, looking at a screen and closing it never runs the build and
 * never counts. And once one decode has finished ([markProven]) the marker is no longer written, so a later kill (memory,
 * an OEM task killer) cannot disable a build that is known to work on this phone.
 *
 * A false alarm (killed for memory during the first decodes) only costs the speed-up, so it is not permanent: the build is tried
 * again after [RETRY_AFTER_MS] or when the app version changes, with a single strike left.
 */
class VariantGuard(
    private val store: VariantGuardStore,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val appVersion: Int = 0
) {
    companion object {
        const val MAX_CRASHES = 2
        const val RETRY_AFTER_MS = 14L * 24 * 3600 * 1000
    }

    /** Call once per process, before choosing a build. */
    fun recoverAtStart() {
        if (store.inFlight) {
            store.inFlight = false
            store.crashes += 1
            if (store.crashes >= MAX_CRASHES && !store.disabled) {
                store.disabled = true
                store.disabledAtMs = nowMs()
                store.disabledVersion = appVersion
            }
        }
        if (store.disabled && (appVersion != store.disabledVersion || nowMs() - store.disabledAtMs >= RETRY_AFTER_MS)) {
            // Try once more, with one strike left: another crash switches it off again.
            store.disabled = false
            store.proven = false
            store.crashes = MAX_CRASHES - 1
        }
    }

    val allowed: Boolean get() = !store.disabled

    /** Runs [block] (native code of the dot-product build) with the in-flight marker armed until it is proven. */
    fun <T> run(block: () -> T): T {
        if (store.proven) return block()
        store.inFlight = true
        try {
            return block()
        } finally {
            store.inFlight = false
        }
    }

    /** A whole decode finished with the dot-product build. */
    fun markProven() {
        if (!store.proven) store.proven = true
        if (store.crashes != 0) store.crashes = 0
    }
}

object NativeVariantSelector {
    /**
     * @param primaryAbi Build.SUPPORTED_ABIS[0]. Only arm64-v8a has a DOTPROD build (and the process must really be 64-bit: see NativeLoader).
     * @param dotprodSupported result of [CpuFeatures.hasDotprod]
     * @param guardAllows result of [VariantGuard.allowed]
     */
    fun select(primaryAbi: String?, dotprodSupported: Boolean, guardAllows: Boolean, dotprodLibPresent: Boolean = true): NativeVariant =
        if (primaryAbi == "arm64-v8a" && dotprodSupported && guardAllows && dotprodLibPresent) NativeVariant.DOTPROD
        else NativeVariant.BASELINE
}
