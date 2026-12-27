package com.nkyuu.dooropener

import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountRevisionEdgeTest {
    private val revisions = AccountRevision()
    private var stored = "A"

    @Test
    fun concurrentLoginsLeaveOnlyTheLastCommitCurrent() {
        val (_, a) = revisions.capture { stored }
        val start = CyclicBarrier(2)
        val workers = Executors.newFixedThreadPool(2)
        val commits = mutableListOf<String>()
        try {
            val results = listOf("B", "C").map { account ->
                workers.submit(Callable {
                    start.await(5, TimeUnit.SECONDS)
                    account to revisions.commitLogin {
                        stored = account
                        commits.add(account)
                    }
                })
            }
            val tokens = results.map { it.get(5, TimeUnit.SECONDS) }.toMap()
            assertEquals(listOf("B", "C"), commits.sorted())
            val winner = commits.last()
            assertEquals(winner, stored)
            assertSame(tokens.getValue(winner), revisions.capture { stored }.second)
            assertFalse(revisions.runIfCurrent(a) { stored = "late A" })
            assertFalse(revisions.runIfCurrent(tokens.getValue(commits.first())) { stored = "late refresh" })
            assertEquals(winner, stored)
        } finally {
            workers.shutdownNow()
        }
    }

    @Test
    fun loginAndRefreshCallbacksFromBBothExpireWhenCCommits() {
        val b = revisions.commitLogin { stored = "B" }
        val (_, refresh) = revisions.capture { stored }
        assertTrue(revisions.runIfCurrent(refresh) { stored = "B refreshed" })
        val c = revisions.commitLogin { stored = "C" }
        val assignments = mutableListOf<String>()
        assertTrue(revisions.runIfCurrent(c) { assignments.add("C") })
        assertFalse(revisions.runIfCurrent(b) { assignments.add("B") })
        assertFalse(revisions.runIfCurrent(refresh) { assignments.add("B refreshed") })
        assertEquals(listOf("C"), assignments)
        assertEquals("C", stored)
    }

    @Test
    fun repeatedChecksRunEachCurrentWriteAndRejectEveryStaleWrite() {
        val (_, a) = revisions.capture { stored }
        var writes = 0
        repeat(2) { assertTrue(revisions.runIfCurrent(a) { writes++ }) }
        revisions.commitLogin { stored = "B" }
        repeat(2) { assertFalse(revisions.runIfCurrent(a) { writes++ }) }
        assertEquals(2, writes)
    }

    @Test
    fun returningToTheSameAccountNeverReusesAnOutstandingToken() {
        val (_, original) = revisions.capture { stored }
        val seen = hashSetOf(original)
        repeat(65_536) { index ->
            val next = revisions.commitLogin { stored = if (index % 2 == 0) "B" else "A" }
            assertTrue(seen.add(next))
        }
        assertFalse(revisions.runIfCurrent(original) { stored = "old A" })
        assertEquals("A", stored)
    }
}
