package com.nkyuu.dooropener

import com.nkyuu.dooropener.DoorFob.FobNotificationEvent
import com.nkyuu.dooropener.DoorFob.StatusReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue

class DoorFobStatusTest {
    private val notifications = ArrayBlockingQueue<FobNotificationEvent>(16)
    private val reader = StatusReader(notifications, timeoutMs = 0)
    private val statusUuid = UUID.fromString("0000ff13-0000-1000-8000-00805f9b34fb")

    private fun status(code: Byte) = FobNotificationEvent(statusUuid, byteArrayOf(code))

    // Each await follows one write ACK. An empty poll times out immediately.
    @Test
    fun lateNotificationThenReadForACannotHideNetworkFailure() {
        val lateA = status(0)
        val readA = status(0)
        val readB = status(4)

        // TLC states 4–8. Both A callbacks arrive before the fallback poll.
        val a = reader.awaitStatus {
            notifications.add(lateA)
            reader.offerRead(readA)
            true
        }
        // B's notification is still pending. The old FIFO returned A's second zero.
        val b = reader.awaitStatus {
            reader.offerRead(readB)
            true
        }

        assertEquals(listOf(0, 4), listOf(a, b).map { it.value.first().toInt() })
        assertSame(readA, a)
        assertSame(readB, b)
    }

    @Test
    fun equalStatusBytesStillComeFromDifferentReads() {
        val readA = status(0)
        val readB = status(0)
        assertSame(readA, reader.awaitStatus {
            reader.offerRead(readA)
            true
        })

        notifications.add(status(0)) // A arrives after B was written and acknowledged.
        assertSame(readB, reader.awaitStatus {
            reader.offerRead(readB)
            true
        })
    }

    @Test
    fun lateCredentialNotificationCannotReplaceMissingNetworkRead() {
        reader.awaitStatus {
            reader.offerRead(status(0))
            true
        }
        assertThrows(DoorFobException::class.java) {
            reader.awaitStatus {
                notifications.add(status(0))
                true // GATT started the read, but no successful callback followed.
            }
        }
    }

    @Test
    fun timelyNotificationsNeedNoExplicitReads() {
        for (event in listOf(status(0), status(4))) {
            notifications.add(event)
            assertSame(event, reader.awaitStatus { error("unexpected read") })
        }
    }

    @Test
    fun onlyNetworkNotificationTimesOut() {
        val notifyA = status(0)
        val readB = status(4)
        notifications.add(notifyA)
        assertSame(notifyA, reader.awaitStatus { error("unexpected credential read") })
        assertSame(readB, reader.awaitStatus {
            reader.offerRead(readB)
            true
        })
    }

    @Test
    fun credentialsOnlyTimeoutConsumesOneFailure() {
        val readA = status(4)
        var starts = 0
        assertSame(readA, reader.awaitStatus {
            starts++
            reader.offerRead(readA)
            true
        })
        assertEquals(1, starts)
    }

    @Test
    fun deviceInfoReadUsesOriginalQueue() {
        val info = FobNotificationEvent(
            UUID.fromString("0000ff11-0000-1000-8000-00805f9b34fb"), "fob".toByteArray()
        )
        reader.offerRead(info)
        assertSame(info, notifications.poll())
    }

    @Test
    fun rejectedReadReportsStartFailure() {
        val failure = assertThrows(DoorFobException::class.java) { reader.awaitStatus { false } }
        assertEquals("读取状态失败", failure.message)
    }

    @Test
    fun resetDropsPendingReadsAndRestoresNotifications() {
        assertThrows(DoorFobException::class.java) { reader.awaitStatus { true } }
        reader.offerRead(status(0)) // Completion after timeout, just before session reset.
        notifications.clear()
        reader.reset()

        val notifyA = status(0)
        val readB = status(4)
        notifications.add(notifyA)
        assertSame(notifyA, reader.awaitStatus { error("read-only mode leaked") })
        assertSame(readB, reader.awaitStatus {
            reader.offerRead(readB)
            true
        })
    }
}
