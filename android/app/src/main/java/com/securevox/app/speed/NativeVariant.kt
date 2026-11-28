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
    const val HWCAP_FPHP = 1L shl 9
    const val HWCAP_ASIMDHP = 1L shl 10
    const val HWCAP_ASIMDDP = 1L shl 20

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
    private val NEEDED = listOf("asimddp", "asimdhp")

    /**
     * True only when the evidence says every core has the dot-product and half-precision vector instructions.
     * [hwcap] and [cpuinfo] are each optional (a read can fail), but at least one must be present; whichever is
     * present must agree, and a core without the flags vetoes it.
     */
    fun hasDotprod(hwcap: Long?, cpuinfo: List<Set<String>>?): Boolean {
        val needHw = HWCAP_ASIMDDP or HWCAP_ASIMDHP
        val hwOk = hwcap?.let { it and needHw == needHw }
        val cpuOk = cpuinfo?.takeIf { it.isNotEmpty() }?.all { set -> NEEDED.all { it in set } }
        if (hwOk == null && cpuOk == null) return false
        return (hwOk ?: true) && (cpuOk ?: true)
    }
}

/** Remembers whether a DOTPROD attempt finished. Backed by SharedPreferences in the app; faked in tests. */
interface VariantGuardStore {
    /** Attempts that started and never reported success. */
    var unfinishedAttempts: Int
    var disabled: Boolean
}

/**
 * Crash-loop protection for the DOTPROD build. A SIGILL kills the process and cannot be caught, so the only defence is
 * to notice it afterwards: [beforeLoad] counts an attempt, [afterSuccess] (called when the first real transcription
 * has run) clears it. If the process died in between, the count survives; after [MAX_UNFINISHED] such attempts the
 * variant is switched off for good on this phone. A false positive (the process was killed for another reason) only
 * costs the roughly 25% speed-up, which is why the limit is two, not one.
 */
class VariantGuard(private val store: VariantGuardStore) {
    companion object {
        const val MAX_UNFINISHED = 2
    }

    val allowed: Boolean get() = !store.disabled

    /** Call right before loading the DOTPROD library. Returns false when it must not be loaded. */
    fun beforeLoad(): Boolean {
        if (store.disabled) return false
        if (store.unfinishedAttempts >= MAX_UNFINISHED) {
            store.disabled = true
            return false
        }
        store.unfinishedAttempts += 1
        return true
    }

    fun afterSuccess() {
        if (store.unfinishedAttempts != 0) store.unfinishedAttempts = 0
    }
}

object NativeVariantSelector {
    /**
     * @param primaryAbi Build.SUPPORTED_ABIS[0]. Only arm64-v8a has a DOTPROD build.
     * @param dotprodSupported result of [CpuFeatures.hasDotprod]
     * @param guardAllows result of [VariantGuard.allowed]
     */
    fun select(primaryAbi: String?, dotprodSupported: Boolean, guardAllows: Boolean, dotprodLibPresent: Boolean = true): NativeVariant =
        if (primaryAbi == "arm64-v8a" && dotprodSupported && guardAllows && dotprodLibPresent) NativeVariant.DOTPROD
        else NativeVariant.BASELINE
}
