package com.securevox.app.speed

import kotlinx.coroutines.sync.Mutex

/**
 * One speech model in memory at a time, across the speed probe, Instant notes and Background notes. A model is hundreds of MB
 * of native memory (and a second copy is what takes a 2 GB phone over the edge), and every one of them is loaded on its own
 * thread by WorkManager, so without this two notes for different recordings, or a note and the probe, could each hold one.
 *
 * Jobs [lock] and wait their turn (cancellable: a stopped job leaves the queue at once). The probe only [tryLock]s: it is a
 * convenience, so it reports "busy" and tries again later instead of delaying a note. Live captions load their own, smaller
 * context under MemoryPolicy; they only look at [isHeld] to stay out of a running job's way.
 */
object ModelGate {
    private val mutex = Mutex()

    val isHeld: Boolean get() = mutex.isLocked

    suspend fun lock(owner: Any) = mutex.lock(owner)

    fun tryLock(owner: Any): Boolean = mutex.tryLock(owner)

    fun unlock(owner: Any) = mutex.unlock(owner)

    fun holdsLock(owner: Any): Boolean = mutex.holdsLock(owner)
}
