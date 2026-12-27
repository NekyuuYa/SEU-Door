package com.nkyuu.dooropener

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.TimeoutException

/** NFC-04: timeout rounds and final exhaustion are recorded, and a recovered tag ends the loop. */
class NfcRecoveryTest {
    @Test
    fun exhaustionLogsEveryTimeoutAndTerminalEvent() {
        val logs = mutableListOf<String>()
        var toggles = 0
        val result = awaitRecoveryRounds(
            rounds = 3,
            isCurrent = { true },
            isResumed = { true },
            toggle = { toggles++ },
            enable = {},
            await = { throw TimeoutException("round timeout") },
            log = { logs += it }
        )

        assertNull(result)
        assertEquals(3, toggles)
        assertEquals(
            listOf(
                "recovery timeout round=1/3",
                "recovery timeout round=2/3",
                "recovery timeout round=3/3",
                "recovery exhausted after 3 rounds"
            ),
            logs
        )
    }

    @Test
    fun recoveredTagOnLaterRoundIsReturnedWithoutExhaustedLog() {
        val logs = mutableListOf<String>()
        val recovered = Any()
        var round = 0
        val result = awaitRecoveryRounds(
            rounds = 3,
            isCurrent = { true },
            isResumed = { true },
            toggle = {},
            enable = { round++ },
            await = {
                if (round < 2) throw TimeoutException("not yet")
                recovered
            },
            log = { logs += it }
        )

        assertSame(recovered, result)
        assertEquals(listOf("recovery timeout round=1/3"), logs)
    }

    @Test
    fun supersededOrPausedRecoveryStopsWithoutLoggingExhaustion() {
        val logs = mutableListOf<String>()
        val result = awaitRecoveryRounds<String>(
            rounds = 3,
            isCurrent = { false },
            isResumed = { true },
            toggle = { error("must not toggle after supersession") },
            enable = { error("must not enable after supersession") },
            await = { error("must not await after supersession") },
            log = { logs += it }
        )
        assertNull(result)
        assertEquals(emptyList<String>(), logs)
    }
}
