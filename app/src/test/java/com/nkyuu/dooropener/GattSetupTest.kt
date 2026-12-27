package com.nkyuu.dooropener

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

// Same device, distinct GATT objects. Value equality would accept a stale callback.
private data class Handle(val device: String)

private class Event(
    val gatt: Handle,
    val success: Boolean = true,
    val connected: Boolean = true,
    val uuid: String = "CLIENT_CONFIG_UUID"
)

class GattSetupTest {
    private val first = Handle("door")
    private val retry = first.copy()

    // Use a real bounded FIFO, but advance a virtual clock instead of blocking.
    private class Events(capacity: Int) : ArrayBlockingQueue<Event>(capacity) {
        val waitsMs = mutableListOf<Long>()
        var delayMs = 0L
        private var nowMs = 0L

        override fun poll(timeout: Long, unit: TimeUnit): Event? {
            waitsMs += unit.toMillis(timeout)
            nowMs += delayMs
            return poll()
        }

        fun await(gatt: Handle) =
            pollForGatt(gatt, 10_000L, { TimeUnit.MILLISECONDS.toNanos(nowMs) }) { it.gatt }
    }

    private val connection = Events(4)
    private val services = Events(2)
    private val descriptor = Events(4)
    private val decisions = mutableListOf<Event>()

    // Mirror connectOnce's stage checks and record only events returned by pollForGatt.
    private fun ready(gatt: Handle): Boolean {
        fun decide(queue: Events) = queue.await(gatt)?.also { decisions.add(it) }
        val link = decide(connection) ?: return false
        if (!link.success || !link.connected) return false
        if (decide(services)?.success != true) return false
        val write = decide(descriptor) ?: return false
        return write.success && write.uuid == "CLIENT_CONFIG_UUID"
    }

    @Test fun lateDisconnectCannotRejectHealthyRetry() {
        assertNull(connection.await(first))
        connection.clear()
        connection.add(Event(first, connected = false)) // Disconnect after reset and close.
        val connected = Event(retry)
        connection.add(connected)

        assertSame(connected, connection.await(retry))
        assertTrue(connection.isEmpty())
    }

    @Test fun lateServiceSuccessCannotStartDescriptorWrite() {
        assertNull(services.await(first))
        services.clear()
        val connected = Event(retry)
        connection.add(connected)
        services.add(Event(first))

        assertFalse(ready(retry))
        assertEquals(listOf(connected), decisions)
        assertTrue(services.isEmpty())
        assertTrue(descriptor.waitsMs.isEmpty())
    }

    @Test fun sameUuidSuccessCannotCompletePendingRetryDescriptor() {
        assertNull(descriptor.await(first))
        descriptor.clear()
        val connected = Event(retry)
        val discovered = Event(retry)
        connection.add(connected)
        services.add(discovered)
        descriptor.add(Event(first, uuid = "CLIENT_CONFIG_UUID"))

        assertFalse(ready(retry))
        assertEquals(listOf(connected, discovered), decisions)
        assertTrue(descriptor.isEmpty())
    }

    @Test fun readyRequiresThreeCurrentSuccessesInOrder() {
        // Attempt one timed out during discovery, attempt two during its descriptor write.
        val third = retry.copy()
        val connected = Event(third)
        val discovered = Event(third)
        val written = Event(third)
        connection.add(Event(first, connected = false))
        connection.add(connected)
        services.add(Event(first, success = false))
        services.add(discovered)
        descriptor.add(Event(retry, uuid = written.uuid))
        descriptor.add(written)

        assertTrue(ready(third))
        assertEquals(listOf(connected, discovered, written), decisions)
        assertTrue(decisions.all { it.gatt === third && it.success })
    }

    @Test fun currentFailuresRejectSetupEvenAfterForeignSuccess() {
        val stages = listOf(connection, services, descriptor)
        for ((index, queue) in stages.withIndex()) {
            decisions.clear()
            stages.take(index).forEach { it.add(Event(retry)) }
            queue.add(Event(first))
            val failure = Event(retry, success = false)
            queue.add(failure)

            assertFalse(ready(retry))
            assertEquals(index + 1, decisions.size)
            assertSame(failure, decisions.last())
        }
    }

    @Test fun discardsShareOneDeadlineEvenWithTwoOlderHandles() {
        val third = retry.copy()
        connection.delayMs = 5_000L
        connection.add(Event(first))
        connection.add(Event(retry))
        val late = Event(third)
        connection.add(late)

        assertNull(connection.await(third))
        assertEquals(listOf(10_000L, 5_000L), connection.waitsMs)
        assertSame(late, connection.peek())
    }
}

class GattSetupEdgeTest {
    private val first = Handle("door")
    private val second = first.copy()
    private val current = first.copy()

    @Test fun twoOldHandlesAndADuplicateBeforeCurrentSuccess() {
        val queue = ArrayBlockingQueue<Event>(4)
        val stale = Event(first, connected = false)
        val result = Event(current)
        queue.add(stale)
        queue.add(Event(second))
        queue.add(stale)
        queue.add(result)

        assertSame(result, queue.pollForGatt(current, 10_000L) { it.gatt })
        assertTrue(queue.isEmpty())
    }

    @Test fun staleOverflowDropsCurrentOfferAndCannotDecideTheWait() {
        for (capacity in listOf(2, 4)) {
            val queue = ArrayBlockingQueue<Event>(capacity)
            val duplicate = Event(first)
            repeat(capacity) { assertTrue(queue.offer(duplicate)) }
            assertFalse(queue.offer(Event(current)))

            // Freeze the clock so every stale entry is examined before the empty poll.
            assertNull(queue.pollForGatt(current, 1L, { 0L }) { it.gatt })
            assertTrue(queue.isEmpty())
        }
    }

    @Test fun zeroTimeoutLeavesQueuedCurrentEventUntouched() {
        val queue = ArrayBlockingQueue<Event>(2)
        val result = Event(current)
        queue.add(result)
        assertNull(queue.pollForGatt(current, 0L, { 0L }) { it.gatt })
        assertSame(result, queue.peek())
    }

    @Test fun oneMillisecondExpiresDuringDiscardThenANewWaitCanSucceed() {
        val queue = ArrayBlockingQueue<Event>(2)
        val result = Event(current)
        queue.add(Event(first))
        queue.add(result)
        var now = 0L

        assertNull(queue.pollForGatt(current, 1L, { now }) {
            now += TimeUnit.MILLISECONDS.toNanos(1L)
            it.gatt
        })
        assertSame(result, queue.peek())
        assertSame(result, queue.pollForGatt(current, 1L, { now }) { it.gatt })
    }

    @Test(timeout = 2_000L) fun emptyQueueTimesOutWithoutAnEvent() {
        val queue = ArrayBlockingQueue<Event>(2)
        assertNull(queue.pollForGatt(current, 1L) { it.gatt })
    }
}
