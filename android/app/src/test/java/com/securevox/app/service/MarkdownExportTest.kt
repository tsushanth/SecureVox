package com.securevox.app.service

import androidx.test.core.app.ApplicationProvider
import com.securevox.app.data.model.TranscriptSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MarkdownExportTest {
    private val service = ExportService(ApplicationProvider.getApplicationContext())

    private fun seg(i: Int, text: String, speaker: Int = -1) =
        TranscriptSegment(recordingId = "r", text = text, startTimeMs = i * 1000L, endTimeMs = i * 1000L + 900, segmentIndex = i, speaker = speaker)

    @Test
    fun headerAndSpeakerParagraphs() {
        val meta = RecordingMeta("Team *sync*", createdAt = 1_760_000_000_000L, durationMs = 65_000L)
        val md = service.generateContent(listOf(seg(0, "Hello there.", 0), seg(1, "Hi.", 1)), ExportFormat.MD, header = meta)
        val lines = md.lines()

        assertEquals("# Team \\*sync\\*", lines[0])
        assertEquals("", lines[1])
        assertTrue("date and duration line: ${lines[2]}", lines[2].endsWith(" · 1:05"))
        assertEquals("", lines[3])
        assertEquals("**Speaker 1:** Hello there.\n\n**Speaker 2:** Hi.\n", lines.drop(4).joinToString("\n"))
    }

    @Test
    fun unlabelledSegmentsHaveNoPrefix() {
        val md = service.generateContent(listOf(seg(0, "One."), seg(1, "Two.")), ExportFormat.MD)
        assertEquals("One.\n\nTwo.\n", md)
    }

    @Test
    fun txtIsUnchangedByHeader() {
        val segs = listOf(seg(0, "One."), seg(1, "Two."))
        assertEquals("One.\n\nTwo.", service.generateContent(segs, ExportFormat.TXT, header = RecordingMeta("T", 0, 0)))
    }
}
