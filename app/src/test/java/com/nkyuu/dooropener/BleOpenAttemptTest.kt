package com.nkyuu.dooropener

import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private class Screen {
    val busy = AtomicBoolean(false)
    var destroyed = false
    val rendered = mutableListOf<String>()
    private val queue = ArrayDeque<Runnable>()

    fun attempt(id: Int, mac: String = "") = BleOpenAttempt(
        id, mac, busy,
        post = queue::addLast,
        isDestroyed = { destroyed },
        onIdle = { rendered += "ClearBusy" }
    )

    val pending get() = queue.size

    fun drain() {
        while (queue.isNotEmpty()) queue.removeFirst().run()
    }
}

class BleOpenAttemptTest {
    @Test
    fun recreationDuringConnectRefusesOverlapAndDropsOldCallbacks() {
        val a = Screen()
        val first = a.attempt(41)
        assertTrue(first.tryLaunch { first.postUi { a.rendered += "Connecting" } })
        a.drain()
        assertEquals(listOf("Connecting"), a.rendered)
        a.destroyed = true
        val atDestroy = a.rendered.toList()

        val b = Screen()
        try {
            assertFalse(b.attempt(41).tryLaunch { error("second worker launched") })
            assertFalse(b.busy.get())
            assertTrue(a.busy.get())
            first.postUi { a.rendered += "Progress" }
            first.postUi { a.rendered += "Result" }
            assertFalse(b.attempt(41).tryLaunch { error("released before finish") })
        } finally {
            first.finish()
        }

        // Retry before A's queued cleanup runs.
        assertFalse(a.busy.get())
        val retry = b.attempt(41)
        assertTrue(retry.tryLaunch { retry.postUi { b.rendered += "Connecting" } })
        try {
            a.drain()
            assertEquals(atDestroy, a.rendered)
            assertTrue(b.busy.get())
            retry.postUi { b.rendered += "Result" }
        } finally {
            retry.finish()
        }
        b.drain()
        assertEquals(listOf("Connecting", "Result", "ClearBusy"), b.rendered)
    }

    @Test
    fun errorQueuedBeforeDestructionCannotShowCaptchaOrRenderCleanup() {
        val a = Screen()
        val first = a.attempt(42)
        assertTrue(first.tryLaunch {})
        first.postUi {
            a.rendered += "Error"
            a.rendered += "CaptchaDialog"
        }
        a.destroyed = true
        first.finish()
        a.drain()
        assertTrue(a.rendered.isEmpty())
        val retry = Screen().attempt(42)
        assertTrue(retry.tryLaunch {})
        retry.finish()
    }

    @Test
    fun threadStartFailureReleasesBothClaimsAndPropagates() {
        val screen = Screen()
        val failure = IllegalStateException("start failed")
        val thrown = assertThrows(IllegalStateException::class.java) {
            screen.attempt(43).tryLaunch { throw failure }
        }
        assertSame(failure, thrown)
        assertFalse(screen.busy.get())
        screen.drain()
        assertEquals(listOf("ClearBusy"), screen.rendered)
        val retry = screen.attempt(43)
        assertTrue(retry.tryLaunch {})
        retry.finish()
    }

    @Test
    fun macFallbackIsNormalizedAndOtherDoorsStillRespectLocalBusy() {
        val a = Screen()
        val b = Screen()
        val first = a.attempt(0, " aa:bb:cc:dd:ee:ff ")
        assertTrue(first.tryLaunch {})
        try {
            assertFalse(b.attempt(0, "AA-BB-CC-DD-EE-FF").tryLaunch { error("same door") })
            assertFalse(a.attempt(44).tryLaunch { error("same screen") })
            assertTrue(a.busy.get())
            val other = b.attempt(44)
            assertTrue(other.tryLaunch {})
            other.finish()
        } finally {
            first.finish()
        }
    }
}

class BleOpenEdgeCaseTest {
    @Test
    fun recreationDuringRetryKeepsDoorUntilSuccessOrFailure() {
        val outcomes = listOf("Result", "Error")
        for (firstOutcome in outcomes) {
            for (retryOutcome in outcomes) {
                val a = Screen()
                val first = a.attempt(51)
                assertTrue(first.tryLaunch {})
                a.destroyed = true
                val b = Screen()
                assertFalse(b.attempt(51).tryLaunch { error("A still owns the door") })
                first.postUi { a.rendered += firstOutcome }
                first.finish()

                val retry = b.attempt(51)
                assertTrue(retry.tryLaunch { retry.postUi { b.rendered += "Connecting" } })
                b.drain()
                b.destroyed = true
                val c = Screen()
                try {
                    a.drain()
                    assertTrue(a.rendered.isEmpty())
                    assertTrue(b.busy.get())
                    retry.postUi { b.rendered += retryOutcome }
                    assertFalse(c.attempt(51).tryLaunch { error("B still owns the door") })
                    assertFalse(c.busy.get())
                } finally {
                    retry.finish()
                }

                val next = c.attempt(51)
                assertTrue(next.tryLaunch {})
                try {
                    b.drain()
                    assertEquals(listOf("Connecting"), b.rendered)
                    assertTrue(c.busy.get())
                } finally {
                    next.finish()
                }
            }
        }
    }

    @Test
    fun callbacksQueuedOnBothSidesOfDestructionDrainWithoutRendering() {
        val a = Screen()
        val open = a.attempt(52)
        assertTrue(open.tryLaunch {})
        repeat(3) { open.postUi { a.rendered += "Progress before destroy" } }
        a.destroyed = true
        repeat(3) { open.postUi { a.rendered += "Progress after destroy" } }
        open.postUi { a.rendered += "Result" }
        open.finish()
        assertEquals(8, a.pending)
        a.drain()
        assertEquals(0, a.pending)
        assertTrue(a.rendered.isEmpty())
        assertFalse(a.busy.get())
    }

    @Test
    fun distinctStoredIdsCanShareANormalizedMac() {
        val first = Screen().attempt(53, " aa:bb:cc:dd:ee:ff ")
        val second = Screen().attempt(54, "AA-BB-CC-DD-EE-FF")
        assertTrue(first.tryLaunch {})
        try {
            assertTrue(second.tryLaunch {})
            try {
                assertFalse(Screen().attempt(53).tryLaunch { error("same stored ID") })
            } finally {
                second.finish()
            }
        } finally {
            first.finish()
        }
    }

    @Test
    fun secondOpenOwnsLocalBusyWhilePreviousCleanupDrains() {
        val screen = Screen()
        val first = screen.attempt(55)
        assertTrue(first.tryLaunch {})
        assertFalse(screen.attempt(55).tryLaunch { error("duplicate tap") })
        assertTrue(screen.busy.get())
        assertEquals(0, screen.pending)
        first.finish()

        val second = screen.attempt(55)
        assertTrue(second.tryLaunch {})
        try {
            screen.drain()
            assertTrue(screen.busy.get())
            assertEquals(emptyList<String>(), screen.rendered)
            assertFalse(Screen().attempt(55).tryLaunch { error("second key lost") })
        } finally {
            second.finish()
        }
        screen.drain()
        assertFalse(screen.busy.get())
        assertEquals(listOf("ClearBusy"), screen.rendered)
    }
}
