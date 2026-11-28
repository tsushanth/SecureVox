package com.securevox.app.speed

import androidx.work.WorkInfo
import com.securevox.app.whisper.WhisperLanguage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ProbeSupportTest {

    private fun wav(rate: Int = 16_000, channels: Int = 1, bits: Int = 16, samples: ShortArray = shortArrayOf(0, 16384, -16384, 32767), extraChunk: Boolean = false): ByteArray {
        val data = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { b -> samples.forEach { b.putShort(it) } }.array()
        val out = ByteArrayOutputStream()
        fun le32(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
        fun le16(v: Int) = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array()
        out.write("RIFF".toByteArray()); out.write(le32(0)); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); out.write(le32(16)); out.write(le16(1)); out.write(le16(channels)); out.write(le32(rate))
        out.write(le32(rate * channels * bits / 8)); out.write(le16(channels * bits / 8)); out.write(le16(bits))
        if (extraChunk) { out.write("LIST".toByteArray()); out.write(le32(5)); out.write(byteArrayOf(1, 2, 3, 4, 5, 0)) } // odd size + pad byte
        out.write("data".toByteArray()); out.write(le32(data.size)); out.write(data)
        return out.toByteArray()
    }

    @Test
    fun decodesSixteenKilohertzMonoPcm() {
        val f = ProbeClip.decodeWav(wav())!!
        assertEquals(4, f.size)
        assertEquals(0f, f[0], 0f)
        assertEquals(0.5f, f[1], 1e-6f)
        assertEquals(-0.5f, f[2], 1e-6f)
        assertEquals(32767 / 32768f, f[3], 1e-6f)
    }

    @Test
    fun skipsOtherChunksIncludingOddSizedOnes() {
        assertEquals(4, ProbeClip.decodeWav(wav(extraChunk = true))!!.size)
    }

    @Test
    fun refusesAnythingThatIsNotTheExpectedFormat() {
        assertNull(ProbeClip.decodeWav(wav(rate = 44_100)))
        assertNull(ProbeClip.decodeWav(wav(channels = 2)))
        assertNull(ProbeClip.decodeWav(wav(bits = 8)))
        assertNull(ProbeClip.decodeWav(ByteArray(10)))
        assertNull(ProbeClip.decodeWav("not a wav file at all, just some text of enough length to pass the size check".toByteArray()))
    }

    @Test
    fun aTruncatedDataChunkIsReadAsFarAsItGoes() {
        val full = wav(samples = ShortArray(100) { it.toShort() })
        val cut = full.copyOf(full.size - 50)
        assertEquals(75, ProbeClip.decodeWav(cut)!!.size)
    }

    @Test
    fun hindiTimesTheHindiClipAndEverythingElseTheEnglishOne() {
        assertEquals("hi", ProbeClip.idFor(WhisperLanguage.HINDI))
        assertEquals("hi", ProbeClip.idFor(WhisperLanguage.HINGLISH))
        for (l in listOf(WhisperLanguage.ENGLISH, WhisperLanguage.AUTO, WhisperLanguage.SPANISH, WhisperLanguage.JAPANESE)) {
            assertEquals(l.name, "en", ProbeClip.idFor(l))
        }
        assertEquals("probe/probe_hi.wav", ProbeClip.assetFor("hi"))
        assertEquals("hi", ProbeClip.decoderLanguage("hi"))
        assertEquals("en", ProbeClip.decoderLanguage("en"))
    }

    // The bundled assets themselves: small, the right format, and short enough for a probe.
    private fun asset(name: String): File = listOf(File("src/main/assets/probe/$name"), File("app/src/main/assets/probe/$name")).first { it.isFile }

    @Test
    fun bundledClipsAreTinyAndShort() {
        for (id in listOf("hi", "en")) {
            val bytes = asset("probe_$id.wav").readBytes()
            val samples = ProbeClip.decodeWav(bytes)
            assertNotNull(id, samples)
            val ms = samples!!.size * 1000L / 16_000
            assertTrue("$id is $ms ms", ms in 1_000..SpeedPolicy.PROBE_MAX_CLIP_MS)
            assertTrue("$id is ${bytes.size} bytes", bytes.size < 200_000)
        }
    }

    @Test
    fun bundledClipsCarryTheirLicenceNote() {
        val readme = asset("README.txt").readText()
        assertTrue(readme.contains("CC0"))
        assertTrue(readme.contains("Common Voice"))
    }

    // ---- Stored probe results ----------------------------------------------------------------------------------------

    @Test
    fun probeRecordsRoundTrip() {
        val r = ProbeRecord(0.82, false, null, 1_700_000_000_000, 1_900_000_000, 1, 4_000, 6_900, 4_300.0, 2_480.0, 61)
        assertEquals(r, ProbeRecordCodec.decode(ProbeRecordCodec.encode(r)))
        val t = ProbeRecord(null, true, 5.2, 1L, 2L, 0, 4_000, 40_000)
        assertEquals(t, ProbeRecordCodec.decode(ProbeRecordCodec.encode(t)))
        assertEquals(5.2, t.effectiveRtf!!, 0.0)
    }

    @Test
    fun garbageIsNotARecord() {
        assertNull(ProbeRecordCodec.decode(null))
        assertNull(ProbeRecordCodec.decode(""))
        assertNull(ProbeRecordCodec.decode("1;2;3"))
        assertNull(ProbeRecordCodec.decode("x;0;;1;2;0;4;5;1.0;1.0;3"))
        assertNull(ProbeRecordCodec.decode("0.0;0;;1;2;0;4;5;1.0;1.0;3")) // an rtf of zero is not a measurement
        assertNull(ProbeRecordCodec.decode("NaN;0;;1;2;0;4;5;1.0;1.0;3"))
    }

    // ---- Stop reasons ------------------------------------------------------------------------------------------------

    @Test
    fun stopReasonsBecomePauseReasons() {
        assertNull(StopReasons.pauseFor(WorkInfo.STOP_REASON_CANCELLED_BY_APP))
        assertEquals(PauseReason.LOW_BATTERY, StopReasons.pauseFor(WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW))
        assertEquals(PauseReason.NOT_CHARGING, StopReasons.pauseFor(WorkInfo.STOP_REASON_CONSTRAINT_CHARGING))
        assertEquals(PauseReason.STORAGE_LOW, StopReasons.pauseFor(WorkInfo.STOP_REASON_CONSTRAINT_STORAGE_NOT_LOW))
        assertEquals(PauseReason.FGS_TIMEOUT, StopReasons.pauseFor(WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT))
        assertEquals(PauseReason.SYSTEM_STOP, StopReasons.pauseFor(WorkInfo.STOP_REASON_TIMEOUT))
        assertEquals(PauseReason.SYSTEM_STOP, StopReasons.pauseFor(WorkInfo.STOP_REASON_UNKNOWN))
        assertEquals(PauseReason.SYSTEM_STOP, StopReasons.pauseFor(WorkInfo.STOP_REASON_APP_STANDBY))
    }

    // ---- Decode settings -----------------------------------------------------------------------------------------------

    @Test
    fun retryFlagAndChunkSettings() {
        // Background defaults: retries ON (measured: off drops and loops Hindi words on long audio) and 30 s chunks (15 s cost 7 to 12 WER
        // points in English). Both are switches in Settings.
        assertFalse(DecodeSettings.BACKGROUND_DEFAULT.retriesOff)
        assertEquals(30 * 16_000, DecodeSettings.BACKGROUND_DEFAULT.chunkSamples)
        // Instant keeps what the app always did.
        assertEquals(false, DecodeSettings.INSTANT.retriesOff)
        assertEquals(30 * 16_000, DecodeSettings.INSTANT.chunkSamples)
        assertEquals(15 * 16_000, DecodeSettings(retriesOff = true, shortChunks = true).chunkSamples)
    }

    @Test
    fun threadsAreAllCoresUpToFour() {
        assertEquals(1, ThreadPolicy.threads(0))
        assertEquals(1, ThreadPolicy.threads(1))
        assertEquals(4, ThreadPolicy.threads(4))
        assertEquals(4, ThreadPolicy.threads(8))
        assertEquals(4, ThreadPolicy.threads(16))
    }

    @Test
    fun migrationSqlCreatesTheJobsTable() {
        val sql = com.securevox.app.data.local.SecureVoxDatabase.CREATE_JOBS_TABLE_SQL
        assertEquals(2, sql.size)
        assertTrue(sql[0].startsWith("CREATE TABLE IF NOT EXISTS `transcription_jobs`"))
        assertTrue(sql[0].contains("ON DELETE CASCADE"))
        for (col in listOf("recordingId", "state", "mode", "chunkSamples", "retriesOff", "nextChunk", "nextSegmentIndex", "pause", "onlyWhileCharging", "expectedRtf", "activeMs", "updatedAtMs")) {
            assertTrue(col, sql[0].contains("`$col`"))
        }
        assertTrue(sql[1].contains("index_transcription_jobs_state"))
    }
}
