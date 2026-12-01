package com.securevox.app.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The state the recording foreground service and the recorder's owner share, and what the service does with each command. */
class RecordingSessionTest {
    @Before @After fun reset() = RecordingSession.end()

    @Test
    fun sessionIsActiveBetweenBeginAndEnd() {
        assertFalse(RecordingSession.isActive)
        RecordingSession.begin()
        assertTrue(RecordingSession.isActive)
        RecordingSession.end()
        assertFalse(RecordingSession.isActive)
    }

    @Test
    fun endingWithoutBeginningIsHarmless() {
        RecordingSession.end()
        RecordingSession.end()
        assertFalse(RecordingSession.isActive)
    }

    @Test
    fun serviceLearnsWhenTheRecordingEnds() = runBlocking {
        RecordingSession.begin()
        val ended = CompletableDeferred<Unit>()
        val watcher = launch(Dispatchers.Unconfined) {
            RecordingSession.active.first { !it }
            ended.complete(Unit)
        }
        assertFalse(ended.isCompleted)
        RecordingSession.end()
        withTimeout(2_000) { ended.await() }
        watcher.join()
    }

    @Test
    fun stopRequestWithNobodyListeningIsNotHeard() {
        assertFalse(RecordingSession.requestStop())
    }

    @Test
    fun stopRequestReachesTheRecordersOwner() = runBlocking {
        val received = CompletableDeferred<Unit>()
        val owner = launch(Dispatchers.Unconfined) {
            RecordingSession.stopRequests.first()
            received.complete(Unit)
        }
        assertTrue(RecordingSession.requestStop())
        withTimeout(2_000) { received.await() }
        owner.join()
    }

    @Test
    fun serviceStaysOnlyWhenItIsForegroundAndARecordingIsOn() {
        assertEquals(RecordingServicePolicy.Next.STAY, RecordingServicePolicy.afterStart(promoted = true, sessionActive = true))
    }

    @Test
    fun serviceRestartedWithNoRecordingStopsAtOnce() {
        assertEquals(RecordingServicePolicy.Next.STOP, RecordingServicePolicy.afterStart(promoted = true, sessionActive = false))
    }

    @Test
    fun serviceTheSystemRefusedToPromoteStops() {
        assertEquals(RecordingServicePolicy.Next.STOP, RecordingServicePolicy.afterStart(promoted = false, sessionActive = true))
    }

    @Test
    fun stopButtonKeepsTheServiceUntilTheRecorderHasFinished() {
        assertEquals(RecordingServicePolicy.Next.STAY, RecordingServicePolicy.afterStopRequest(heard = true))
    }

    @Test
    fun stopButtonWithNoRecorderToHearItEndsTheService() {
        assertEquals(RecordingServicePolicy.Next.STOP, RecordingServicePolicy.afterStopRequest(heard = false))
    }
}
