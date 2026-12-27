package com.nkyuu.dooropener

import java.util.ArrayDeque
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountRevisionTest {
    private data class Snapshot(val account: String, val via: String, val offline: Boolean)

    private val revisions = AccountRevision()
    private var stored = Snapshot("A", "original", true)
    private val loginB = Snapshot("B", "settings", false)
    private val queue = ArrayDeque<() -> Unit>()
    private val assignments = mutableListOf<Pair<String, Boolean>>()

    private fun post(revision: AccountRevision.Token, fresh: Snapshot) {
        queue.addLast {
            revisions.runIfCurrent(revision) { assignments.add(fresh.account to fresh.offline) }
        }
    }

    private fun login(fresh: Snapshot) {
        val revision = revisions.commitLogin { stored = fresh }
        post(revision, fresh)
    }

    private fun finishRefresh(revision: AccountRevision.Token, fresh: Snapshot) {
        val saved = revisions.runIfCurrent(revision) { stored = fresh }
        if (saved) post(revision, fresh)
    }

    @Test
    fun automaticSessionResultAfterLoginCannotReplaceBOrPostSuccess() {
        val (a, revision) = revisions.capture { stored }
        login(loginB)
        finishRefresh(revision, a.copy(via = "auto"))

        assertEquals(loginB, stored)
        assertEquals(1, queue.size)
        queue.removeFirst().invoke()
        assertEquals(listOf("B" to false), assignments)
    }

    @Test
    fun manualPasswordFallbackFromACannotOverwriteBAfterDelivery() {
        val (a, revision) = revisions.capture { stored }
        // The session failed. The password retry still uses A's saved login.
        val passwordRetry = { Snapshot(a.account, "fallback", false) }
        login(loginB)
        queue.removeFirst().invoke()
        finishRefresh(revision, passwordRetry())

        assertEquals(loginB, stored)
        assertTrue(queue.isEmpty())
        assertEquals(listOf("B" to false), assignments)
    }

    @Test
    fun automaticCallbackQueuedBeforeLoginCannotAssignWhileBIsPending() {
        val (a, revision) = revisions.capture { stored }
        finishRefresh(revision, a.copy(via = "auto"))
        login(loginB)

        queue.removeFirst().invoke()
        assertTrue(assignments.isEmpty())
        queue.removeFirst().invoke()
        assertEquals(listOf("B" to false), assignments)
        assertEquals(loginB, stored)
    }

    @Test
    fun fallbackSavedBeforeLoginButPostedAfterBCannotWriteEvenAnEqualFlag() {
        val (a, revision) = revisions.capture { stored }
        val fallback = Snapshot(a.account, "fallback", false)
        assertTrue(revisions.runIfCurrent(revision) { stored = fallback })
        login(loginB)
        post(revision, fallback)

        queue.removeFirst().invoke()
        queue.removeFirst().invoke()
        assertEquals(listOf("B" to false), assignments)
        assertEquals(loginB, stored)
    }

    @Test
    fun failedLoginDoesNotInvalidateCurrentRefresh() {
        val (a, revision) = revisions.capture { stored }
        val store = object {
            fun save() { throw IllegalStateException("save failed") }
        }
        assertThrows(IllegalStateException::class.java) {
            revisions.commitLogin { store.save() }
        }
        assertSame(revision, revisions.capture { stored }.second)
        assertEquals(a, stored)
        val fresh = a.copy(via = "fallback", offline = false)
        finishRefresh(revision, fresh)
        queue.removeFirst().invoke()

        assertEquals(fresh, stored)
        assertEquals(listOf("A" to false), assignments)
        assertEquals(revision, revisions.capture { stored }.second)
    }

    @Test
    fun newRefreshAfterLoginCanSaveAndDeliverForB() {
        login(loginB)
        queue.removeFirst().invoke()
        val (b, revision) = revisions.capture { stored }
        assertEquals(loginB, b)
        val fresh = b.copy(via = "manual", offline = true)
        finishRefresh(revision, fresh)
        queue.removeFirst().invoke()

        assertEquals(fresh, stored)
        assertEquals(listOf("B" to false, "B" to true), assignments)
    }

    @Test
    fun captureCommitAndConditionalWritesHoldTheSameMonitor() {
        val (_, before) = revisions.capture { assertTrue(Thread.holdsLock(revisions)) }
        val after = revisions.commitLogin { assertTrue(Thread.holdsLock(revisions)) }
        assertNotSame(before, after)
        assertSame(after, revisions.capture { stored }.second)
        assertFalse(revisions.runIfCurrent(before) { error("stale write") })
        assertTrue(revisions.runIfCurrent(after) { assertTrue(Thread.holdsLock(revisions)) })
    }
}
