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

    private val both = CpuFeatures.HWCAP_ASIMDDP or CpuFeatures.HWCAP_ASIMDHP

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
        val full = setOf("fp", "asimd", "asimdhp", "asimddp")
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
        val a55 = List(8) { setOf("fp", "asimd", "fphp", "asimdhp", "asimddp", "lrcpc") }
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

    // ---- Crash-loop guard (SIGILL cannot be caught, so a process that died is remembered) ---------------------------

    private class FakeStore : VariantGuardStore {
        override var unfinishedAttempts = 0
        override var disabled = false
    }

    @Test
    fun aSuccessfulFirstRunClearsTheAttempt() {
        val s = FakeStore()
        val g = VariantGuard(s)
        assertTrue(g.beforeLoad())
        assertEquals(1, s.unfinishedAttempts)
        g.afterSuccess()
        assertEquals(0, s.unfinishedAttempts)
        assertTrue(g.allowed)
        assertTrue(VariantGuard(s).beforeLoad())
    }

    @Test
    fun twoProcessesThatDiedBeforeFinishingDisableItForGood() {
        val s = FakeStore()
        assertTrue(VariantGuard(s).beforeLoad())   // process 1 starts, dies mid-run (SIGILL)
        assertTrue(VariantGuard(s).beforeLoad())   // process 2 gets one more try
        assertFalse(VariantGuard(s).beforeLoad())  // process 3: two unfinished attempts, switched off
        assertTrue(s.disabled)
        assertFalse(VariantGuard(s).allowed)
        assertFalse(VariantGuard(s).beforeLoad())
        // Success after that cannot re-enable it: only a deliberate reset could.
        VariantGuard(s).afterSuccess()
        assertTrue(s.disabled)
    }

    @Test
    fun oneUnexplainedDeathIsForgivenAfterASuccess() {
        val s = FakeStore()
        VariantGuard(s).beforeLoad()               // killed for memory, not SIGILL
        val g = VariantGuard(s)
        assertTrue(g.beforeLoad())
        g.afterSuccess()
        assertEquals(0, s.unfinishedAttempts)
        assertFalse(s.disabled)
    }
}
