package com.nkyuu.dooropener

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** BLE-03: publication and timeout ownership share one lock; exactly one claimant gets a handle. */
class GattHandoffTest {
    @Test
    fun timelyPublicationTransfersHandleToSession() {
        val handoff = GattHandoff<String>()
        val published = handoff.publish("gatt-1")
        assertNull(published)

        val taken = handoff.take()
        assertEquals("gatt-1", taken)
        assertNull(handoff.expire())
    }

    @Test
    fun expirationBeforePublishClosesThroughPostPath() {
        val handoff = GattHandoff<String>()
        assertNull(handoff.expire())

        val published = handoff.publish("late-gatt")
        assertEquals("late-gatt", published)
        assertNull(handoff.take())
        assertNull(handoff.expire())
    }

    @Test
    fun publicationBeforeExpirationClosesThroughWorkerPath() {
        val handoff = GattHandoff<String>()
        assertNull(handoff.publish("gatt-2"))

        assertEquals("gatt-2", handoff.expire())
        assertNull(handoff.expire())
        assertNull(handoff.take())
    }

    @Test
    fun concurrentPublishAndExpireHaveExactlyOneOwner() {
        repeat(200) {
            val handoff = GattHandoff<String>()
            val ready = CountDownLatch(2)
            val go = CountDownLatch(1)
            var published: String? = null
            var expired: String? = null
            val publisher = Thread {
                ready.countDown()
                check(go.await(5, TimeUnit.SECONDS))
                published = handoff.publish("gatt")
            }
            val expirer = Thread {
                ready.countDown()
                check(go.await(5, TimeUnit.SECONDS))
                expired = handoff.expire()
            }
            publisher.start()
            expirer.start()
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            publisher.join(5_000)
            expirer.join(5_000)

            val owners = listOfNotNull(published, expired)
            assertEquals(listOf("gatt"), owners)
            assertNull(handoff.take())
        }
    }
}
