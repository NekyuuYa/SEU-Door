package com.nkyuu.dooropener

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

/** NFC-04: superseded worker releases only its lock, never the successor's Busy UI. */
class NfcPipelineCleanupTest {
    private val busy = AtomicBoolean(true)
    private val pending = AtomicBoolean(true)
    private val queue = ArrayDeque<Runnable>()
    private var clearCount = 0

    private fun release(attemptGeneration: Long, currentGeneration: Long, claimedBusy: Boolean = true) {
        releaseNfcPipeline(
            claimedBusy = claimedBusy,
            generation = attemptGeneration,
            currentGeneration = { currentGeneration },
            busy = busy,
            pending = pending,
            postUi = queue::addLast,
            clearBusyUi = { clearCount++ }
        )
    }

    @Test
    fun supersededAttemptReleasesLockButNotSuccessorPendingOrBusyUi() {
        release(attemptGeneration = 11L, currentGeneration = 12L)

        assertFalse(busy.get())
        assertTrue(pending.get())
        assertEquals(1, queue.size)
        queue.removeFirst().run()
        assertEquals(0, clearCount)
    }

    @Test
    fun currentAttemptClearsPendingAndBusyUi() {
        release(attemptGeneration = 11L, currentGeneration = 11L)

        assertFalse(busy.get())
        assertFalse(pending.get())
        queue.removeFirst().run()
        assertEquals(1, clearCount)
    }

    @Test
    fun unclaimedAttemptDoesNotTouchAnotherOwnersBusyUi() {
        busy.set(false)
        release(attemptGeneration = 11L, currentGeneration = 12L, claimedBusy = false)

        assertFalse(busy.get())
        assertTrue(pending.get())
        assertTrue(queue.isEmpty())
        assertEquals(0, clearCount)
    }
}
