package com.securevox.app.speed

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelGateTest {
    private val a = Any()
    private val b = Any()
    private val probe = Any()

    @After
    fun release() {
        for (o in listOf(a, b, probe)) if (ModelGate.holdsLock(o)) ModelGate.unlock(o)
    }

    @Test
    fun theProbeDoesNotLoadAModelWhileANoteHoldsOne() = runBlocking {
        ModelGate.lock(a)
        assertTrue(ModelGate.isHeld)
        assertFalse("the probe must report busy", ModelGate.tryLock(probe))
        ModelGate.unlock(a)
        assertTrue(ModelGate.tryLock(probe))
    }

    @Test
    fun aNoteWaitsForTheProbeInsteadOfLoadingASecondModel() = runBlocking {
        assertTrue(ModelGate.tryLock(probe))
        val order = mutableListOf<String>()
        val started = CompletableDeferred<Unit>()
        val job = async {
            started.complete(Unit)
            ModelGate.lock(a)
            order += "note"
        }
        started.await(); delay(50)
        assertTrue("the note must still be waiting", order.isEmpty())
        order += "probe-done"; ModelGate.unlock(probe)
        job.await()
        assertEquals(listOf("probe-done", "note"), order)
    }

    @Test
    fun twoInstantNotesDoNotRunTogether() = runBlocking {
        var running = 0; var peak = 0
        suspend fun note(owner: Any) {
            ModelGate.lock(owner)
            try { running++; peak = maxOf(peak, running); delay(30); running-- } finally { ModelGate.unlock(owner) }
        }
        listOf(async { note(a) }, async { note(b) }).forEach { it.await() }
        assertEquals("never two models at once", 1, peak)
    }

    @Test
    fun aStoppedNoteLeavesTheQueueAtOnce() = runBlocking {
        ModelGate.lock(a)
        val waiting = async { ModelGate.lock(b) }
        delay(30)
        waiting.cancelAndJoin()
        ModelGate.unlock(a)
        assertFalse("the cancelled waiter must not own it", ModelGate.holdsLock(b))
        assertFalse(ModelGate.isHeld)
    }
}
