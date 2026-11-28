package com.securevox.app.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Runtime selection of the dot-product native build, with a CPU-feature stub: no device needed. */
class NativeVariantTest {

    private fun auxv(vararg pairs: Pair<Long, Long>): ByteArray {
        val buf = ByteBuffer.allocate(16 * (pairs.size + 1)).order(ByteOrder.LITTLE_ENDIAN)
        for ((t, v) in pairs) { buf.putLong(t); buf.putLong(v) }
        buf.putLong(0); buf.putLong(0)
        return buf.array()
    }

    private val both = CpuFeatures.HWCAP_DOTPROD_BUILD

    @Test
    fun hwcapIsReadFromAuxv() {
        assertEquals(0xABCDL, CpuFeatures.hwcapFromAuxv(auxv(3L to 7L, 16L to 0xABCDL, 26L to 2L)))
        assertNull(CpuFeatures.hwcapFromAuxv(auxv(3L to 7L, 26L to 2L)))
        assertNull(CpuFeatures.hwcapFromAuxv(ByteArray(5)))
        assertNull(CpuFeatures.hwcapFromAuxv(ByteArray(0)))
    }

    @Test
    fun cpuinfoFeatureLinesArePerCore() {
        val text = """
            processor : 0
            Features : fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm lrcpc dcpop asimddp
            CPU implementer : 0x41

            processor : 1
            Features	: fp asimd evtstrm aes
        """.trimIndent()
        val sets = CpuFeatures.cpuinfoFeatureSets(text)
        assertEquals(2, sets.size)
        assertTrue("asimddp" in sets[0])
        assertFalse("asimddp" in sets[1])
    }

    @Test
    fun dotprodNeedsBothFlagsOnEveryCore() {
        val full = setOf("fp", "asimd", "asimdhp", "asimddp", "atomics", "asimdrdm", "crc32")
        assertTrue(CpuFeatures.hasDotprod(both, listOf(full, full)))
        // Only the dot-product bit: the build also uses fp16 vector arithmetic, so no.
        assertFalse(CpuFeatures.hasDotprod(CpuFeatures.HWCAP_ASIMDDP, null))
        assertFalse(CpuFeatures.hasDotprod(CpuFeatures.HWCAP_ASIMDHP, null))
        // hwcap says yes but one core's cpuinfo line says no: veto.
        assertFalse(CpuFeatures.hasDotprod(both, listOf(full, setOf("fp", "asimd"))))
        // hwcap missing, cpuinfo present and complete: accepted.
        assertTrue(CpuFeatures.hasDotprod(null, listOf(full)))
        // hwcap present, cpuinfo unreadable: accepted on hwcap alone (it is the kernel's all-cores value).
        assertTrue(CpuFeatures.hasDotprod(both, null))
        assertTrue(CpuFeatures.hasDotprod(both, emptyList()))
    }

    // Real kernel values, written out from the arm64 hwcap table (arch/arm64/include/uapi/asm/hwcap.h) rather than built from the
    // constants under test: a shifted bit position in CpuFeatures would pass tests built from the same constants.
    // Cortex-A55 phone, /proc/cpuinfo "fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm lrcpc dcpop asimddp"
    // = bits 0-12 (0x1fff) + lrcpc (15) + dcpop (16) + asimddp (20).
    private val a55Hwcap = 0x1fffL or (1L shl 15) or (1L shl 16) or (1L shl 20)

    // Cortex-A53 phone, "fp asimd evtstrm aes pmull sha1 sha2 crc32" = bits 0-7.
    private val a53Hwcap = 0xffL

    @Test
    fun theBitPositionsMatchTheKernelTable() {
        assertEquals(0x119fffL, a55Hwcap)
        assertEquals(1L shl 7, CpuFeatures.HWCAP_CRC32)
        assertEquals(1L shl 8, CpuFeatures.HWCAP_ATOMICS)
        assertEquals(1L shl 9, CpuFeatures.HWCAP_FPHP)
        assertEquals(1L shl 10, CpuFeatures.HWCAP_ASIMDHP)
        assertEquals(1L shl 12, CpuFeatures.HWCAP_ASIMDRDM)
        assertEquals(1L shl 20, CpuFeatures.HWCAP_ASIMDDP)
    }

    @Test
    fun realHwcapValuesDecideCorrectly() {
        assertTrue(CpuFeatures.hasDotprod(a55Hwcap, null))
        assertFalse(CpuFeatures.hasDotprod(a53Hwcap, null))
    }

    @Test
    fun everyFeatureTheBuildMayUseIsRequired() {
        // Dropping any one of these from the requirement must fail a test.
        for ((name, bit) in listOf(
            "asimddp" to CpuFeatures.HWCAP_ASIMDDP, "asimdhp" to CpuFeatures.HWCAP_ASIMDHP, "atomics" to CpuFeatures.HWCAP_ATOMICS,
            "asimdrdm" to CpuFeatures.HWCAP_ASIMDRDM, "crc32" to CpuFeatures.HWCAP_CRC32
        )) {
            assertFalse("hwcap without $name", CpuFeatures.hasDotprod(a55Hwcap and bit.inv(), null))
            val cores = listOf(setOf("asimddp", "asimdhp", "atomics", "asimdrdm", "crc32") - name)
            assertFalse("cpuinfo without $name", CpuFeatures.hasDotprod(null, cores))
        }
    }

    @Test
    fun noEvidenceMeansNoDotprod() {
        assertFalse(CpuFeatures.hasDotprod(null, null))
        assertFalse(CpuFeatures.hasDotprod(null, emptyList()))
        assertFalse(CpuFeatures.hasDotprod(0L, listOf(setOf("fp", "asimd"))))
    }

    @Test
    fun cortexA53PhoneGetsTheBaselineBuild() {
        // 8x Cortex-A53 (Helio G35 class): fp asimd, no dot product.
        val a53 = List(8) { setOf("fp", "asimd", "evtstrm", "aes", "pmull", "sha1", "sha2", "crc32", "cpuid") }
        val dot = CpuFeatures.hasDotprod(0x8fL, a53)
        assertEquals(NativeVariant.BASELINE, NativeVariantSelector.select("arm64-v8a", dot, true))
    }

    @Test
    fun cortexA55PhoneGetsDotprod() {
        val a55 = List(8) { setOf("fp", "asimd", "crc32", "atomics", "fphp", "asimdhp", "asimdrdm", "lrcpc", "asimddp") }
        val dot = CpuFeatures.hasDotprod(both, a55)
        assertEquals(NativeVariant.DOTPROD, NativeVariantSelector.select("arm64-v8a", dot, true))
    }

    @Test
    fun otherAbisAlwaysUseTheBaseline() {
        for (abi in listOf("armeabi-v7a", "x86_64", "x86", null, "riscv64")) {
            assertEquals(abi, NativeVariant.BASELINE, NativeVariantSelector.select(abi, true, true))
        }
    }

    @Test
    fun aDisabledOrMissingBuildFallsBack() {
        assertEquals(NativeVariant.BASELINE, NativeVariantSelector.select("arm64-v8a", true, guardAllows = false))
        assertEquals(NativeVariant.BASELINE, NativeVariantSelector.select("arm64-v8a", true, true, dotprodLibPresent = false))
    }

    // ---- Crash-loop guard (SIGILL cannot be caught, so a run that died is remembered) -----------------------------------

    private class FakeStore : VariantGuardStore {
        override var inFlight = false
        override var crashes = 0
        override var proven = false
        override var disabled = false
        override var disabledAtMs = 0L
        override var disabledVersion = 0
    }

    private var clock = 1_000_000_000L
    private fun guard(store: VariantGuardStore, version: Int = 10) = VariantGuard(store, { clock }, version).also { it.recoverAtStart() }

    /** One process: starts, optionally runs native code, optionally dies inside it. */
    private fun process(store: VariantGuardStore, runs: Int = 0, dieInRun: Boolean = false, version: Int = 10, success: Boolean = false): Boolean {
        val g = guard(store, version)
        val allowed = g.allowed
        if (allowed) {
            repeat(runs) { i ->
                if (dieInRun && i == runs - 1) {
                    // The process is killed inside native code: no finally block runs, so whatever the guard had written stays on disk.
                    var onDisk = false
                    g.run { onDisk = store.inFlight }
                    store.inFlight = onDisk
                } else {
                    g.run { }
                    if (success) g.markProven()
                }
            }
        }
        return allowed
    }

    @Test
    fun ordinaryLaunchesNeverDisableIt() {
        // The old guard counted launches: three launches that never finished a chunk switched the build off for good.
        val s = FakeStore()
        repeat(10) { assertTrue(process(s, runs = 0)) }
        assertFalse(s.disabled)
        assertEquals(0, s.crashes)
    }

    @Test
    fun launchesThatLoadAndReturnNormallyDoNotCount() {
        val s = FakeStore()
        repeat(10) { assertTrue(process(s, runs = 2)) } // runs that returned (even without proving) are not crashes
        assertFalse(s.disabled)
    }

    @Test
    fun aSuccessfulFirstDecodeProvesTheBuild() {
        val s = FakeStore()
        assertTrue(process(s, runs = 1, success = true))
        assertTrue(s.proven)
        assertEquals(0, s.crashes)
    }

    @Test
    fun twoProcessesThatDiedInsideNativeCodeDisableItAndTheThirdUsesTheBaseline() {
        val s = FakeStore()
        assertTrue(process(s, runs = 1, dieInRun = true))   // process 1: SIGILL
        assertTrue(process(s, runs = 1, dieInRun = true))   // process 2 gets one more try, SIGILL again
        assertFalse(process(s))                              // process 3: switched off
        assertTrue(s.disabled)
    }

    @Test
    fun oneUnexplainedDeathBeforeProofIsForgiven() {
        val s = FakeStore()
        process(s, runs = 1, dieInRun = true)               // killed for memory, not SIGILL
        assertTrue(process(s, runs = 1, success = true))    // next process finishes a decode: proven, strikes cleared
        assertEquals(0, s.crashes)
        assertFalse(s.disabled)
    }

    @Test
    fun afterProofLaterKillsAreNeverBlamedOnTheBuild() {
        val s = FakeStore()
        process(s, runs = 1, success = true)
        repeat(5) { process(s, runs = 3, dieInRun = true) } // an OEM task killer, again and again
        assertFalse(s.disabled)
        assertTrue(process(s))
    }

    @Test
    fun theMarkerIsWrittenBeforeNativeCodeRunsAndClearedWhenItReturns() {
        val s = FakeStore()
        val g = guard(s)
        var seen = false
        g.run { seen = s.inFlight }
        assertTrue("the marker must be on disk while native code runs", seen)
        assertFalse(s.inFlight)
    }

    @Test
    fun anExceptionInNativeCodeIsNotACrash() {
        val s = FakeStore()
        val g = guard(s)
        try { g.run { throw IllegalStateException("model failed to load") } } catch (_: IllegalStateException) { }
        assertFalse(s.inFlight)
        assertEquals(0, s.crashes)
    }

    @Test
    fun disabledIsTriedAgainAfterTwoWeeks() {
        val s = FakeStore()
        process(s, runs = 1, dieInRun = true); process(s, runs = 1, dieInRun = true)
        assertFalse(process(s))
        clock += VariantGuard.RETRY_AFTER_MS - 1
        assertFalse(process(s))
        clock += 1
        assertTrue(process(s))
        assertFalse(s.disabled)
        // One strike is left: a single crash now switches it off again.
        process(s, runs = 1, dieInRun = true)
        assertFalse(process(s))
    }

    @Test
    fun disabledIsTriedAgainAfterAnAppUpdate() {
        val s = FakeStore()
        process(s, runs = 1, dieInRun = true, version = 10); process(s, runs = 1, dieInRun = true, version = 10)
        assertFalse(process(s, version = 10))
        assertTrue(process(s, version = 11))
    }

    @Test
    fun aMissingLibraryAndLaunchesBeforeFirstUseLeaveNoTrace() {
        // NativeLoader no longer touches the counters when the dot-product library cannot be linked (it used to zero real crash history).
        val s = FakeStore().apply { crashes = 1 }
        val g = guard(s)
        assertTrue(g.allowed)
        assertEquals(1, s.crashes)
    }
}
