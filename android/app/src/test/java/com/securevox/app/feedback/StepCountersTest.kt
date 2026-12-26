package com.securevox.app.feedback

import com.securevox.app.util.funnel.Dim
import com.securevox.app.util.funnel.FunnelModel
import com.securevox.app.util.funnel.ImportFailClass
import com.securevox.app.util.funnel.InputVia
import com.securevox.app.util.funnel.MicResult
import com.securevox.app.util.funnel.StartFailClass
import com.securevox.app.util.funnel.Step
import com.securevox.app.util.funnel.TranscribeFailClass
import com.securevox.app.util.funnel.ValueKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StepCountersTest {
    private fun t(step: Step, vararg dims: Dim) = StepCounters.trigger(step, dims)

    @Test fun countedStepsUseTheLedgerNames() {
        assertEquals("setup_shown", t(Step.SETUP_SHOWN))
        assertEquals("recording_started", t(Step.RECORDING_STARTED))
        assertEquals("import_started", t(Step.IMPORT_STARTED, InputVia.IMPORT_PICKER))   // via is not part of the name
        assertEquals("transcription_completed", t(Step.TRANSCRIPTION_COMPLETED))
        assertEquals("download_completed", t(Step.DOWNLOAD_COMPLETED, FunnelModel.BASE))   // the model is not part of the name
        assertEquals("mic_result_granted", t(Step.MIC_RESULT, MicResult.GRANTED))
        assertEquals("value_action_export_txt", t(Step.VALUE_ACTION, ValueKind.EXPORT_TXT))
        assertEquals("rec_start_failed_mic_unavailable", t(Step.RECORDING_START_FAILED, StartFailClass.MIC_UNAVAILABLE))
        assertEquals("transcribe_failed_model_init_failed", t(Step.TRANSCRIPTION_FAILED, TranscribeFailClass.MODEL_INIT_FAILED))
    }

    @Test fun otherStepsStayOnThePhone() {
        assertNull(t(Step.FIRST_OPEN))            // Activation counts it once per install
        assertNull(t(Step.RETURNED))
        assertNull(t(Step.SETTING_CHANGED))
        assertNull(t(Step.REPORT_PROBLEM_OPENED))
        assertNull(t(Step.RATING_ASK))
    }

    @Test fun everyPossibleNameFitsTheServerPatternWithARobotTag() {
        val values: List<Dim> = MicResult.entries + ValueKind.entries + StartFailClass.entries + ImportFailClass.entries + TranscribeFailClass.entries
        val names = StepCounters.COUNTED.flatMap { s -> listOf(t(s)) + values.map { t(s, it) } }.filterNotNull().toSet()
        for (n in names) {
            assertTrue(n, n.length <= StepCounters.MAX_LEN)
            assertTrue(n, Regex("^[A-Za-z0-9][A-Za-z0-9_.-]{0,47}$").matches("$n.robot_maybe"))
        }
    }

    @Test fun wiredToTheLedger() {
        val app = File("src/main/java/com/securevox/app/SecureVoxApp.kt").readText()
        assertTrue(app.contains("StepCounters::onStep"))
    }
}
