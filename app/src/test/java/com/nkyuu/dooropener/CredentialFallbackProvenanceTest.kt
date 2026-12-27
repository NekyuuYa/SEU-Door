package com.nkyuu.dooropener

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/** NFC-01: fallback failures keep the original refresh failure as suppressed provenance. */
class CredentialFallbackProvenanceTest {
    @Test
    fun manualAndStaleSitesRetainBothFailures() {
        for (site in listOf("manual", "stale")) {
            val refreshFailure = IllegalStateException("$site-refresh-failure")
            val fallbackFailure = IllegalArgumentException("$site-sync-failure")
            val terminal = assertThrows(IllegalArgumentException::class.java) {
                runWithPasswordFallback(
                    hasPassword = true,
                    refresh = { throw refreshFailure },
                    passwordFallback = { throw fallbackFailure }
                )
            }
            assertSame(fallbackFailure, terminal)
            assertEquals(listOf(refreshFailure), terminal.suppressed.toList())
            assertTrue(terminal.suppressed.single().message!!.contains("$site-refresh-failure"))
        }
    }

    @Test
    fun blankPasswordRethrowsOriginalRefreshFailureWithoutFallback() {
        val refreshFailure = IllegalStateException("no session")
        var fallbackCalls = 0
        val terminal = assertThrows(IllegalStateException::class.java) {
            runWithPasswordFallback(
                hasPassword = false,
                refresh = { throw refreshFailure },
                passwordFallback = {
                    fallbackCalls++
                    throw AssertionError("fallback must not run")
                }
            )
        }
        assertSame(refreshFailure, terminal)
        assertEquals(0, fallbackCalls)
    }

    @Test
    fun fallbackSuccessIsReturnedAndBusyCanBeReleasedByCaller() {
        val busy = AtomicBoolean(false)
        val result = try {
            busy.set(true)
            runWithPasswordFallback(
                hasPassword = true,
                refresh = { throw IllegalStateException("session expired") },
                passwordFallback = { "fresh" }
            )
        } finally {
            busy.set(false)
        }
        assertEquals("fresh", result)
        assertEquals(false, busy.get())
    }
}
