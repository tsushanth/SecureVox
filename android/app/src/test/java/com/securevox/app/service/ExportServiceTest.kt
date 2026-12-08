package com.securevox.app.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.securevox.app.data.DictionaryCorrector
import com.securevox.app.data.model.TranscriptSegment
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExportServiceTest {

    private val service = ExportService(ApplicationProvider.getApplicationContext<Context>())

    private fun seg(i: Int, text: String, speaker: Int = -1) = TranscriptSegment(
        recordingId = "r", text = text, startTimeMs = i * 1000L, endTimeMs = i * 1000L + 900, segmentIndex = i, speaker = speaker
    )

    @Test
    fun txtAppliesDictionaryAndSpeakerLabels() {
        val segments = listOf(seg(0, "i work at openai", speaker = 0), seg(1, "me too", speaker = 1))
        assertEquals(
            "Speaker 1: i work at OpenAI\n\nSpeaker 2: me too",
            service.generateContent(segments, ExportFormat.TXT, DictionaryCorrector(listOf("OpenAI")))
        )
    }

    @Test
    fun txtWithoutSpeakersHasNoPrefix() {
        val segments = listOf(seg(0, "hello openai"), seg(1, "bye"))
        assertEquals(
            "hello OpenAI\n\nbye",
            service.generateContent(segments, ExportFormat.TXT, DictionaryCorrector(listOf("OpenAI")))
        )
    }
}
