package com.nkyuu.dooropener

import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialWriterTest {
    private val a = DoorCredentialSnapshot(
        serverUrl = "server", authServerUrl = "auth", phone = "first", password = "",
        userId = "A", identityCode = "one", projectId = 1, appId = 2, deviceId = 11,
        credentialId = "idA", bleMac = "macA", credentialHex = "A0".repeat(32),
        sessionSecret = "sessionA", updatedAt = 1L
    )
    private val b = a.copy(
        userId = "B", deviceId = 22, phone = "second", credentialId = "idB",
        sessionSecret = "sessionB", credentialHex = "B0".repeat(32), updatedAt = 2L
    )
    private val reply = "a1".repeat(32)
    private val live = AtomicReference<DoorCredentialSnapshot?>(a)
    private val first = CredentialWriter(live::get, live::set)
    private val second = CredentialWriter(live::get, live::set)

    @Test fun saveBeforeRotationLoadKeepsAllOfB() {
        second.save(b)
        assertNull(first.updateCredential(a, reply))
        assertEquals(b, live.get())
    }

    @Test fun saveAttemptedBetweenLoadAndCommitPublishesAfterRotation() {
        val loaded = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val paused = CredentialWriter({
            val local = live.get()
            loaded.countDown()
            check(resume.await(10, SECONDS))
            local
        }, live::set)
        val rotation = FutureTask { paused.updateCredential(a, reply) }
        val save = FutureTask { second.save(b) }
        val saver = Thread(save)
        Thread(rotation).start()
        try {
            assertTrue(loaded.await(5, SECONDS))
            saver.start()
            // Observe actual monitor contention before releasing the loaded A.
            val deadline = System.nanoTime() + SECONDS.toNanos(5)
            while (saver.state != Thread.State.BLOCKED && !save.isDone && System.nanoTime() < deadline) {
                Thread.yield()
            }
            assertEquals(Thread.State.BLOCKED, saver.state)
            assertSame(a, live.get())
        } finally {
            resume.countDown()
        }
        val rotated = requireNotNull(rotation.get(5, SECONDS))
        assertEquals(reply.uppercase(), rotated.credentialHex)
        save.get(5, SECONDS)
        assertEquals(b.copy(updatedAt = rotated.updatedAt + 1), live.get())
    }

    @Test fun everyNonemptyCombinationOfKeyChangesRejectsWithoutWriting() {
        // Seed directly so even a changed user or device with an equal timestamp is tested.
        val guard = CredentialWriter(live::get) { error("stale rotation wrote a snapshot") }
        for (user in listOf(a.userId, b.userId)) {
            for (device in listOf(a.deviceId, b.deviceId)) {
                for (revision in listOf(a.updatedAt, b.updatedAt)) {
                    if (user == a.userId && device == a.deviceId && revision == a.updatedAt) continue
                    val replacement = b.copy(userId = user, deviceId = device, updatedAt = revision)
                    live.set(replacement)
                    assertNull(guard.updateCredential(a, reply))
                    assertSame(replacement, live.get())
                }
            }
        }
    }

    @Test fun uncontendedRotationChangesOnlyHexAndRevisionAndCannotReplay() {
        val rotated = requireNotNull(first.updateCredential(a, reply))
        assertTrue(rotated.updatedAt > a.updatedAt)
        assertEquals(a.copy(credentialHex = reply.uppercase(), updatedAt = rotated.updatedAt), live.get())
        assertNull(second.updateCredential(a, b.credentialHex))
        assertSame(rotated, live.get())
    }

    @Test fun sameDeviceFullSavesAdvanceRepeatedAndOlderTimestamps() {
        val replacement = a.copy(credentialHex = b.credentialHex)
        second.save(replacement)
        assertEquals(replacement.copy(updatedAt = 2L), live.get())
        assertNull(first.updateCredential(a, reply))
        second.save(replacement.copy(updatedAt = 0L))
        assertNull(first.updateCredential(a, reply))
        assertEquals(replacement.copy(updatedAt = 3L), live.get())
    }

    @Test fun saveAfterLockKeyCommitSurvivesTheRetryResponse() {
        val retry = requireNotNull(first.updateCredential(a, reply))
        val login = b.copy(updatedAt = retry.updatedAt + 10)
        second.save(login)
        assertNull(first.updateCredential(retry, "c2".repeat(32)))
        assertEquals(login, live.get())
    }

    @Test fun onlineRetryUsesThePublishedRevisionEvenIfTimestampWasReused() {
        val fresh = a.copy(credentialHex = "c2".repeat(32), sessionSecret = "new")
        val retry = requireNotNull(first.updateIfCurrent(a) { fresh })
        assertEquals(fresh.copy(credentialHex = "C2".repeat(32), updatedAt = a.updatedAt + 1), retry)
        assertNull(first.updateCredential(fresh, reply))
        val rotated = requireNotNull(first.updateCredential(retry, reply))
        assertTrue(rotated.updatedAt > retry.updatedAt)
        assertEquals(retry.copy(credentialHex = reply.uppercase(), updatedAt = rotated.updatedAt), live.get())
    }

    @Test fun newLoginDuringOnlineRefreshRejectsTheLateSave() {
        second.save(b)
        assertNull(first.updateIfCurrent(a) { a.copy(credentialHex = reply) })
        assertEquals(b, live.get())
    }

    @Test fun invalidHexAndMissingRecordNeverPublish() {
        val guard = CredentialWriter(live::get) { error("unexpected write") }
        for (bad in listOf("", reply.drop(1), reply + "0", "Z".repeat(64))) {
            assertNull(guard.updateCredential(a, bad))
        }
        live.set(null)
        assertNull(guard.updateCredential(a, reply))
    }
}

class CredentialWriterEdgeTest {
    private val a = DoorCredentialSnapshot(
        serverUrl = "server", authServerUrl = "auth", phone = "first", password = "",
        userId = "A", identityCode = "one", projectId = 1, appId = 2, deviceId = 11,
        credentialId = "idA", bleMac = "macA", credentialHex = "A0".repeat(32),
        sessionSecret = "sessionA", updatedAt = 10L
    )
    private val b = a.copy(userId = "B", deviceId = 22, credentialHex = "B0".repeat(32))
    private val reply = "A1".repeat(32)
    private val live = AtomicReference(a)
    private val writer = CredentialWriter(live::get, live::set)

    @Test fun twoFullSavesContendWhileRotationHoldsItsLoadedRecord() {
        val loaded = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val paused = CredentialWriter({
            val current = live.get()
            loaded.countDown()
            check(resume.await(10, SECONDS))
            current
        }, live::set)
        val rotation = FutureTask { paused.updateCredential(a, reply) }
        val c = b.copy(userId = "C", deviceId = 33, credentialHex = "C0".repeat(32))
        val records = listOf(b, c)
        val saves = records.map { record ->
            val other = CredentialWriter(live::get, live::set)
            FutureTask { other.save(record) }
        }
        val threads = saves.map { Thread(it) }
        Thread(rotation).start()
        try {
            assertTrue(loaded.await(5, SECONDS))
            threads.forEach { it.start() }
            val deadline = System.nanoTime() + SECONDS.toNanos(5)
            for (thread in threads) {
                while (thread.isAlive && thread.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                    Thread.yield()
                }
                assertEquals(Thread.State.BLOCKED, thread.state)
            }
            assertSame(a, live.get())
        } finally {
            resume.countDown()
        }
        val rotated = requireNotNull(rotation.get(5, SECONDS))
        val saved = saves.map { it.get(5, SECONDS) }
        assertEquals(records, saved.map { it.copy(updatedAt = a.updatedAt) })
        val ordered = saved.sortedBy { it.updatedAt }
        assertEquals(rotated.updatedAt + 1, ordered.first().updatedAt)
        assertEquals(rotated.updatedAt + 2, ordered.last().updatedAt)
        assertNull(writer.updateCredential(rotated, reply))
        assertSame(ordered.last(), live.get())
    }

    @Test fun failureBeforePublicationDoesNotConsumeARevision() {
        val failing = CredentialWriter(live::get) { throw java.io.IOException("before write") }
        assertThrows(java.io.IOException::class.java) { failing.save(b) }
        assertThrows(java.io.IOException::class.java) { failing.updateCredential(a, reply) }
        assertSame(a, live.get())
        assertEquals(b.copy(updatedAt = 11L), writer.save(b))
        assertNull(writer.updateCredential(a, reply))
    }

    @Test fun exceptionAfterPublicationLeavesTheNewRecordVisible() {
        val failing = CredentialWriter(live::get) {
            live.set(it)
            throw java.io.IOException("after write")
        }
        assertThrows(java.io.IOException::class.java) { failing.save(b) }
        assertNull(writer.updateCredential(a, reply))
        assertEquals(b.copy(updatedAt = 11L), live.get())
    }

    @Test fun exhaustedRevisionCannotWrapOrReuseTheLastKey() {
        live.set(a.copy(updatedAt = Long.MAX_VALUE - 1))
        val last = writer.save(b.copy(updatedAt = Long.MIN_VALUE))
        assertEquals(Long.MAX_VALUE, last.updatedAt)
        val guard = CredentialWriter(live::get) { error("overflow reached publication") }
        assertThrows(ArithmeticException::class.java) { guard.save(a) }
        assertThrows(ArithmeticException::class.java) { guard.updateCredential(last, reply) }
        assertSame(last, live.get())
    }

    @Test fun staleSameDeviceCannotOverwriteReusedTimestampOrRepeatedCredential() {
        val newer = writer.save(a.copy(sessionSecret = "new"))
        assertEquals(a.updatedAt + 1, newer.updatedAt)
        assertNull(writer.updateCredential(a, reply))
        assertNull(writer.updateIfCurrent(a) { b })
        assertSame(newer, live.get())
    }

    @Test fun replayingMalformedRepliesCannotAdvanceOrRestoreARevision() {
        val bad = reply.dropLast(1) + "G"
        repeat(2) { assertNull(writer.updateCredential(a, bad)) }
        assertSame(a, live.get())
        val rotated = requireNotNull(writer.updateCredential(a, reply))
        repeat(2) {
            assertNull(writer.updateCredential(a, bad))
            assertNull(writer.updateCredential(rotated, bad))
        }
        assertNull(writer.updateCredential(a, reply))
        assertSame(rotated, live.get())
    }
}
