package com.securevox.app.speed

import com.securevox.app.whisper.WhisperModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedPolicyTest {

    // ---- Thresholds are pinned: changing one must be a conscious edit of this test --------------------------------

    @Test
    fun thresholdsArePinned() {
        assertEquals(0.7, SpeedPolicy.INSTANT_MAX_RTF, 0.0)
        assertEquals(0.5, SpeedPolicy.INSTANT_MAX_RTF_LOW_RAM, 0.0)
        assertEquals(1.3, SpeedPolicy.ETA_MARGIN, 0.0)
        assertEquals(1.0, SpeedPolicy.SWITCH_RTF, 0.0)
        assertEquals(2, SpeedPolicy.SWITCH_CHUNKS)
        assertEquals(1.3, SpeedPolicy.ESTIMATE_TOLERANCE, 0.0)
        assertEquals(8_000L, SpeedPolicy.PROBE_MAX_CLIP_MS)
    }

    // ---- Probe decision --------------------------------------------------------------------------------------------

    @Test
    fun instantOnlyAtOrBelowSevenTenths() {
        assertEquals(TranscriptionMode.INSTANT, SpeedPolicy.decide(0.40, false))
        assertEquals(TranscriptionMode.INSTANT, SpeedPolicy.decide(0.70, false))
        assertEquals(TranscriptionMode.BACKGROUND, SpeedPolicy.decide(0.7001, false))
        assertEquals(TranscriptionMode.BACKGROUND, SpeedPolicy.decide(1.1, false))
        assertEquals(TranscriptionMode.BACKGROUND, SpeedPolicy.decide(4.4, false))
    }

    @Test
    fun lowRamDevicesNeedABetterScore() {
        assertEquals(TranscriptionMode.INSTANT, SpeedPolicy.decide(0.5, true))
        assertEquals(TranscriptionMode.BACKGROUND, SpeedPolicy.decide(0.6, true))
    }

    @Test
    fun anAppUpdateDoesNotChangeTheKey() {
        // The key has no app version: an update must not orphan the saved speed result (it used to, and Automatic then fell back to Background).
        assertFalse(key().id().contains("app"))
        assertEquals(key().id(), key().copy().id())
    }

    @Test
    fun aLostResultIsNotSlowness() {
        // No result (new phone, cleared data, changed build): Automatic keeps the old behaviour while a silent probe fills the gap.
        assertEquals(TranscriptionMode.INSTANT, SpeedPolicy.autoMode(null, false))
        assertEquals(TranscriptionMode.INSTANT, SpeedPolicy.autoMode(null, true))
        // A real measurement still decides.
        assertEquals(TranscriptionMode.INSTANT, SpeedPolicy.autoMode(0.4, false))
        assertEquals(TranscriptionMode.BACKGROUND, SpeedPolicy.autoMode(1.1, false))
        assertEquals(TranscriptionMode.BACKGROUND, SpeedPolicy.autoMode(0.6, true))
    }

    @Test
    fun noMeasurementMeansBackground() {
        assertEquals(TranscriptionMode.BACKGROUND, SpeedPolicy.decide(null, false))
    }

    @Test
    fun userChoiceAlwaysWins() {
        assertEquals(TranscriptionMode.INSTANT, SpeedPolicy.decide(4.0, true, ModeChoice.INSTANT))
        assertEquals(TranscriptionMode.BACKGROUND, SpeedPolicy.decide(0.1, false, ModeChoice.BACKGROUND))
        assertEquals(TranscriptionMode.INSTANT, SpeedPolicy.decide(null, false, ModeChoice.INSTANT))
    }

    @Test
    fun rtfRejectsNonsense() {
        assertNull(SpeedPolicy.rtf(0, 5_000))
        assertNull(SpeedPolicy.rtf(5_000, 0))
        assertEquals(1.1, SpeedPolicy.rtf(5_500, 5_000)!!, 1e-9)
    }

    // ---- Time estimate ---------------------------------------------------------------------------------------------

    @Test
    fun etaIsMeasuredTimeTimesMargin() {
        // A 10 minute note at 1.1x real time with the 1.3 margin: 10 * 1.1 * 1.3 = 14.3 min -> 15
        assertEquals(15, SpeedPolicy.etaMinutes(1.1, 10 * 60_000L))
        // 1 minute at 0.4x: 0.52 min -> at least 1 minute
        assertEquals(1, SpeedPolicy.etaMinutes(0.4, 60_000L))
        // Float noise must not add a minute: exactly 6 minutes stays 6
        assertEquals(6, SpeedPolicy.etaMinutes(1.0, 6 * 60_000L, margin = 1.0))
    }

    @Test
    fun scalingFromAnotherModelUsesRatiosAndExtraMargin() {
        assertEquals(0.4, SpeedPolicy.scaledRtf(0.4, WhisperModel.TINY, WhisperModel.TINY), 1e-9)
        // Tiny 0.4 -> Base: 0.4 * 2 * 1.25 = 1.0
        assertEquals(1.0, SpeedPolicy.scaledRtf(0.4, WhisperModel.TINY, WhisperModel.BASE), 1e-9)
        // Small probed at 2.8 -> Tiny: 2.8 / 7 * 1.25 = 0.5
        assertEquals(0.5, SpeedPolicy.scaledRtf(2.8, WhisperModel.SMALL, WhisperModel.TINY), 1e-9)
        // Same architecture: the compact Hindi model costs what Tiny costs
        assertEquals(SpeedPolicy.costRatio(WhisperModel.TINY), SpeedPolicy.costRatio(WhisperModel.TINY_HI), 0.0)
    }

    @Test
    fun measuredEnglishRatiosMatchTheCatalogue() {
        // hindi-eval/lowend-performance.md 2.1: Tiny 0.40, Base 0.79, Small 2.89 on four little cores.
        assertEquals(0.79 / 0.40, SpeedPolicy.costRatio(WhisperModel.BASE), 0.05 * 2.0)
        assertEquals(2.89 / 0.40, SpeedPolicy.costRatio(WhisperModel.SMALL), 0.5)
    }

    // ---- Projection from a short clip -------------------------------------------------------------------------------

    private fun m(clipMs: Long, enc: Double, decodeMs: Double, tokens: Int) = ProbeMeasurement(clipMs, enc, decodeMs, tokens, (enc + decodeMs).toLong())

    @Test
    fun projectionMatchesThePixelMeasurementsOnLittleCores() {
        // Pixel 9 Pro, four little cores: encoder 4.3 s per window.
        // Hindi: decoder 0.62 s per second of audio, 15 tokens per second (measured 1.08 to 1.17 at retries off; errs slightly slow).
        val hindi = SpeedPolicy.projectedRtf(m(4_000, 4_300.0, 2_480.0, 61))!!
        assertEquals(1.2, hindi, 0.1)
        assertTrue(hindi in 1.08..1.35)
        // English: decoder 0.12 s per second of audio, 5.6 tokens per second (measured 0.39 to 0.41).
        val english = SpeedPolicy.projectedRtf(m(3_200, 4_300.0, 384.0, 18))!!
        assertEquals(0.40, english, 0.06)
    }

    @Test
    fun aShortClipIsNotMistakenForALongNote() {
        // The naive wall time of the 3.2 s English clip is about 4.7 s = 1.5x real time, which would wrongly say Background.
        val naive = (4_300.0 + 384.0) / 3_200
        assertTrue(naive > SpeedPolicy.INSTANT_MAX_RTF)
        assertTrue(SpeedPolicy.projectedRtf(m(3_200, 4_300.0, 384.0, 18))!! <= SpeedPolicy.INSTANT_MAX_RTF)
    }

    @Test
    fun aFastPhonePassesAndASlowOneDoesNot() {
        // Big cores (0.14 to 0.19 measured for English Tiny): encoder about 1.2 s, decoder a quarter of the little cores' cost.
        val fast = SpeedPolicy.projectedRtf(m(3_200, 1_200.0, 100.0, 18))!!
        assertEquals(TranscriptionMode.INSTANT, SpeedPolicy.decide(fast, false))
        // 3x slower than the Pixel's little cores (an 8x Cortex-A53 phone): Hindi lands well above 1.
        val slow = SpeedPolicy.projectedRtf(m(4_000, 12_900.0, 7_440.0, 61))!!
        assertTrue(slow > 3.0)
        assertEquals(TranscriptionMode.BACKGROUND, SpeedPolicy.decide(slow, false))
    }

    @Test
    fun denserSpeechCostsMoreAndShorterChunksCostLess() {
        val sparse = SpeedPolicy.projectedRtf(m(4_000, 4_300.0, 500.0, 20))!!
        val dense = SpeedPolicy.projectedRtf(m(4_000, 4_300.0, 2_480.0, 61))!!
        assertTrue(dense > sparse)
        // 12.5 tokens per second: a 15 s chunk fits one window, a 30 s chunk needs three (two plus the restart).
        val chunk15 = SpeedPolicy.projectedRtf(m(4_000, 4_300.0, 1_000.0, 50), chunkMs = 15_000)!!
        val chunk30 = SpeedPolicy.projectedRtf(m(4_000, 4_300.0, 1_000.0, 50))!!
        assertTrue("15 s chunks should project faster than 30 s ones", chunk15 < chunk30)
    }

    @Test
    fun projectionRejectsNonsense() {
        assertNull(SpeedPolicy.projectedRtf(m(0, 4_300.0, 500.0, 10)))
        assertNull(SpeedPolicy.projectedRtf(m(4_000, 0.0, 500.0, 10)))
        assertNull(SpeedPolicy.projectedRtf(m(4_000, 4_300.0, -1.0, 10)))
        assertNull(SpeedPolicy.projectedRtf(m(4_000, 4_300.0, 500.0, -1)))
    }

    @Test
    fun hindiNotesWithRetriesGetALongerEstimate() {
        // The probe clip never triggers the decoder's retries; long Hindi notes do (about 2.3x the CPU time measured on a Mac).
        assertEquals(1.0 * SpeedPolicy.HINDI_RETRY_COST_FACTOR, SpeedPolicy.withRetryCost(1.0, isHindiFamily = true, retriesOff = false), 1e-9)
        assertEquals(1.0, SpeedPolicy.withRetryCost(1.0, isHindiFamily = true, retriesOff = true), 0.0)
        assertEquals(1.0, SpeedPolicy.withRetryCost(1.0, isHindiFamily = false, retriesOff = false), 0.0)
        assertTrue(SpeedPolicy.HINDI_RETRY_COST_FACTOR in 2.0..4.0)
    }

    // ---- Pre-guard -------------------------------------------------------------------------------------------------

    @Test
    fun guardRefusesWhenTooHot() {
        assertEquals(ProbeGuard.Verdict.TOO_HOT, ProbeGuard.check(WhisperModel.TINY, 2_000_000_000, 200_000_000, false, Thermal.MODERATE))
        assertEquals(ProbeGuard.Verdict.TOO_HOT, ProbeGuard.check(WhisperModel.TINY, 2_000_000_000, 200_000_000, false, Thermal.SEVERE))
        assertEquals(ProbeGuard.Verdict.OK, ProbeGuard.check(WhisperModel.TINY, 2_000_000_000, 200_000_000, false, Thermal.LIGHT))
    }

    @Test
    fun guardRefusesWhenMemoryCannotFit() {
        // Tiny peak 300 MB x 1.5 = 450 MB free above the kill threshold
        assertEquals(ProbeGuard.Verdict.OK, ProbeGuard.check(WhisperModel.TINY, 700_000_000, 200_000_000, false, 0))
        assertEquals(ProbeGuard.Verdict.TOO_LITTLE_MEMORY, ProbeGuard.check(WhisperModel.TINY, 600_000_000, 200_000_000, false, 0))
        assertEquals(ProbeGuard.Verdict.TOO_LITTLE_MEMORY, ProbeGuard.check(WhisperModel.TINY, 5_000_000_000, 200_000_000, true, 0))
        // Small needs 1.3 GB x 1.5
        assertEquals(ProbeGuard.Verdict.TOO_LITTLE_MEMORY, ProbeGuard.check(WhisperModel.SMALL, 1_500_000_000, 100_000_000, false, 0))
        assertEquals(ProbeGuard.Verdict.OK, ProbeGuard.check(WhisperModel.SMALL, 2_200_000_000, 100_000_000, false, 0))
    }

    @Test
    fun thermalWinsOverMemoryInTheVerdict() {
        assertEquals(ProbeGuard.Verdict.TOO_HOT, ProbeGuard.check(WhisperModel.SMALL, 100, 0, true, Thermal.SEVERE))
    }

    @Test
    fun guardRefusesUnderBatterySaver() {
        // Battery saver lowers the CPU limits on many phones; a probe under it would be cached as the phone's normal speed.
        assertEquals(ProbeGuard.Verdict.BATTERY_SAVER, ProbeGuard.check(WhisperModel.TINY, 2_000_000_000, 200_000_000, false, 0, powerSave = true))
        assertEquals(ProbeGuard.Verdict.OK, ProbeGuard.check(WhisperModel.TINY, 2_000_000_000, 200_000_000, false, 0, powerSave = false))
        // Thermal still outranks it, memory does not.
        assertEquals(ProbeGuard.Verdict.TOO_HOT, ProbeGuard.check(WhisperModel.TINY, 2_000_000_000, 200_000_000, false, Thermal.SEVERE, powerSave = true))
        assertEquals(ProbeGuard.Verdict.BATTERY_SAVER, ProbeGuard.check(WhisperModel.SMALL, 100, 0, true, 0, powerSave = true))
    }

    // ---- Live captions ----------------------------------------------------------------------------------------------

    @Test
    fun anExplicitBackgroundChoiceTurnsLiveCaptionsOff() {
        // It used to be the other way round: only Automatic was gated, so a user who picked Background on a slow phone kept the captions.
        assertFalse(LiveCaptionPolicy.allowed(ModeChoice.BACKGROUND, 0.2, false, false))
        assertFalse(LiveCaptionPolicy.allowed(ModeChoice.BACKGROUND, null, false, false))
    }

    @Test
    fun anExplicitFastChoiceKeepsThem() {
        assertTrue(LiveCaptionPolicy.allowed(ModeChoice.INSTANT, 3.0, true, false))
    }

    @Test
    fun automaticFollowsTheMeasurementAndAMissingResultIsNotSlowness() {
        assertTrue(LiveCaptionPolicy.allowed(ModeChoice.AUTO, 0.4, false, false))
        assertFalse(LiveCaptionPolicy.allowed(ModeChoice.AUTO, 1.1, false, false))
        assertFalse(LiveCaptionPolicy.allowed(ModeChoice.AUTO, 0.6, true, false)) // low-RAM bar is 0.5
        // A lost result (new phone, cleared data) must not switch the captions off.
        assertTrue(LiveCaptionPolicy.allowed(ModeChoice.AUTO, null, false, false))
        assertTrue(LiveCaptionPolicy.allowed(ModeChoice.AUTO, null, true, false))
    }

    @Test
    fun noCaptionsNextToARunningModel() {
        for (c in ModeChoice.entries) assertFalse(c.name, LiveCaptionPolicy.allowed(c, 0.1, false, modelHeld = true))
    }

    // ---- Cache key and re-probe ------------------------------------------------------------------------------------

    private fun key(
        device: String = "Pixel 9 Pro", soc: String = "Tensor G4", dotprod: Boolean = true, model: String = "ggml-tiny.bin",
        sha: String = "be07e048e1e599ad", clip: String = "hi", threads: Int = 4, engine: String = "dotprod-1.7.2", off: Boolean = true
    ) = ProbeKey(device, soc, "arm64-v8a", dotprod, model, sha, clip, threads, engine, off)

    @Test
    fun keyChangesWithEverythingThatChangesSpeed() {
        val base = key().id()
        assertEquals(base, key().id())
        assertFalse(base == key(device = "Redmi 9A").id())
        assertFalse(base == key(soc = "MT6762").id())
        assertFalse(base == key(dotprod = false).id())
        assertFalse(base == key(model = "ggml-base.bin").id())
        assertFalse(base == key(sha = "ddd08df3d88366cf").id())
        assertFalse(base == key(clip = "en").id())
        assertFalse(base == key(threads = 2).id())
        assertFalse(base == key(engine = "neon-1.7.2").id())
        assertFalse(base == key(off = false).id())
    }

    @Test
    fun keyHasNoSeparatorsOrSpacesFromDeviceNames() {
        val id = key(device = "SM-A135F | Galaxy A13", soc = "Exynos 850").id()
        assertEquals(9, id.count { it == '|' })
        assertFalse(id.contains(' '))
    }

    private fun record(ageMs: Long, now: Long, avail: Long = 2_000_000_000, thermal: Int = 0, timedOut: Boolean = false) =
        ProbeRecord(if (timedOut) null else 0.5, timedOut, if (timedOut) 5.0 else null, now - ageMs, avail, thermal, 5_000, 2_500)

    @Test
    fun reprobeReasons() {
        val now = 100L * 24 * 3600 * 1000
        assertEquals(ReprobePolicy.Reason.NEVER_RUN, ReprobePolicy.reason(null, now, 1))
        assertEquals(ReprobePolicy.Reason.NONE, ReprobePolicy.reason(record(1_000, now), now, 2_000_000_000))
        assertEquals(ReprobePolicy.Reason.EXPIRED, ReprobePolicy.reason(record(SpeedPolicy.REPROBE_AFTER_MS + 1, now), now, 2_000_000_000))
    }

    @Test
    fun bigMemoryDropRetestsButNotOnEveryLaunch() {
        val now = 100L * 24 * 3600 * 1000
        // Fresh probe (an hour old): a low reading must not retrigger a probe.
        assertEquals(ReprobePolicy.Reason.NONE, ReprobePolicy.reason(record(3_600_000, now), now, 100_000_000))
        // Two days old and memory is under half of what it was: retest.
        val twoDays = 2L * 24 * 3600 * 1000
        assertEquals(ReprobePolicy.Reason.MEMORY_DROP, ReprobePolicy.reason(record(twoDays, now), now, 900_000_000))
        assertEquals(ReprobePolicy.Reason.NONE, ReprobePolicy.reason(record(twoDays, now), now, 1_100_000_000))
    }

    @Test
    fun hotOrTimedOutProbeIsNotACleanMeasurement() {
        val now = 1L
        assertTrue(ReprobePolicy.isCleanMeasurement(record(0, now)))
        assertFalse(ReprobePolicy.isCleanMeasurement(record(0, now, thermal = Thermal.MODERATE)))
        assertFalse(ReprobePolicy.isCleanMeasurement(record(0, now, timedOut = true)))
        assertEquals(5.0, record(0, now, timedOut = true).effectiveRtf!!, 0.0)
    }

    // ---- Pace monitor ----------------------------------------------------------------------------------------------

    private val chunk = 30_000L

    @Test
    fun shortChunksAreIgnored() {
        val m = PaceMonitor(TranscriptionMode.INSTANT, 0.5)
        assertEquals(PaceEvent.None, m.onChunk(3_000, 60_000))
        assertEquals(PaceEvent.None, m.onChunk(3_000, 60_000))
    }

    @Test
    fun instantJobBehindRealTimeTwiceSwitchesToBackground() {
        val m = PaceMonitor(TranscriptionMode.INSTANT, 0.5)
        assertEquals(PaceEvent.None, m.onChunk(chunk, 40_000)) // 1.33 once: not yet
        assertEquals(PaceEvent.SwitchToBackground, m.onChunk(chunk, 35_000))
    }

    @Test
    fun oneSlowChunkBetweenFastOnesDoesNotSwitch() {
        val m = PaceMonitor(TranscriptionMode.INSTANT, 0.5)
        assertEquals(PaceEvent.None, m.onChunk(chunk, 40_000))
        assertEquals(PaceEvent.None, m.onChunk(chunk, 12_000))
        assertEquals(PaceEvent.None, m.onChunk(chunk, 40_000))
    }

    @Test
    fun backgroundJobsNeverSwitchButUpdateTheEstimate() {
        val m = PaceMonitor(TranscriptionMode.BACKGROUND, 1.0)
        assertEquals(PaceEvent.None, m.onChunk(chunk, 45_000)) // 1.5x vs 1.0 estimate: > 30% over, first time
        val e = m.onChunk(chunk, 51_000) // 1.7x
        assertTrue(e is PaceEvent.UpdateEstimate)
        assertEquals(1.6, (e as PaceEvent.UpdateEstimate).rtf, 1e-9)
        assertEquals(1.6, m.currentRtf!!, 1e-9)
    }

    @Test
    fun withinToleranceKeepsTheEstimate() {
        val m = PaceMonitor(TranscriptionMode.BACKGROUND, 1.0)
        assertEquals(PaceEvent.None, m.onChunk(chunk, 38_000)) // 1.27 < 1.3
        assertEquals(PaceEvent.None, m.onChunk(chunk, 38_000))
        assertEquals(1.0, m.currentRtf!!, 0.0)
    }

    @Test
    fun withoutAPromiseTheMonitorLearnsTheRateSilently() {
        val m = PaceMonitor(TranscriptionMode.BACKGROUND, null)
        assertEquals(PaceEvent.None, m.onChunk(chunk, 30_000))
        assertEquals(PaceEvent.None, m.onChunk(chunk, 60_000))
        assertEquals(1.5, m.currentRtf!!, 1e-9)
    }
}
