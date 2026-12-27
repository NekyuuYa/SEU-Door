package com.nkyuu.dooropener

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** NFC-02 / NFC-03: refreshed retry context and code-27 lock-key fallback semantics. */
class NfcOpenSessionTest {
    private sealed interface Reply {
        data class Response(val value: DoorResponse) : Reply
        data class Failure(val error: Exception) : Reply
    }

    private class ScriptedDoor : (ByteArray, Int, Int) -> ByteArray {
        val replies = ArrayDeque<Reply>()
        val responses = mutableListOf<DoorResponse>()
        val credentialsUsed = mutableListOf<String>()
        val sleeps = mutableListOf<Long>()

        fun fail(error: Exception): ScriptedDoor {
            replies.addLast(Reply.Failure(error))
            return this
        }

        fun response(
            code: Int,
            success: Boolean = false,
            updated: String? = null,
            crcValid: Boolean = true
        ): ScriptedDoor {
            val value = DoorResponse(
                commandId = 0,
                payloadSize = 0,
                frameSize = 0,
                resultCode = code,
                resultMessageResId = rawText("code=$code"),
                crcValid = crcValid,
                updatedCredentialHex = updated,
                isSuccess = success
            )
            responses += value
            replies.addLast(Reply.Response(value))
            return this
        }

        override fun invoke(command: ByteArray, round: Int, attempt: Int): ByteArray {
            val reply = replies.removeFirstOrNull() ?: error("script exhausted at round=$round attempt=$attempt")
            return when (reply) {
                is Reply.Failure -> throw reply.error
                is Reply.Response -> {
                    val index = responses.indexOfFirst { it === reply.value }
                    byteArrayOf(DoorCrypto.FRAME_HEADER, index.toByte(), 0, 0)
                }
            }
        }

        fun parse(frame: ByteArray): DoorResponse {
            return responses[frame[1].toInt() and 0xFF]
        }
    }

    private fun runSession(
        door: ScriptedDoor,
        maxRounds: Int = 3,
        debug: MutableList<String> = mutableListOf(),
        onStaleCredential: ((Int, String?) -> String)? = null
    ): NfcOpenOutcome {
        return runNfcOpenRounds(
            deviceId = 12,
            initialCredentialHex = "old",
            maxRounds = maxRounds,
            attemptsForRound = { 3 },
            buildCommand = { credential ->
                door.credentialsUsed += credential
                credential.toByteArray()
            },
            transceive = door,
            parseResponse = door::parse,
            isAborted = { false },
            onStaleCredential = onStaleCredential,
            debug = { debug += it },
            sleep = { door.sleeps += 1L }
        )
    }

    @Test
    fun refreshedRetryTransportFailureKeepsPriorResponseAndRefreshContext() {
        val stale = DoorResponse(0, 0, 0, 24, rawText("stale"), true, null, false)
        val door = ScriptedDoor()
        door.responses += stale
        door.replies.addLast(Reply.Response(stale))
        val failure = IOException("second transceive failed")
        repeat(3) { door.fail(failure) }
        val debug = mutableListOf<String>()
        var refreshCalls = 0

        val outcome = runSession(door, debug = debug) { code, key ->
            refreshCalls++
            assertEquals(24, code)
            assertNull(key)
            "fresh"
        }

        assertTrue(outcome.refreshedCredential)
        assertSame(stale, outcome.response)
        assertEquals(24, outcome.response.resultCode)
        assertEquals(1, refreshCalls)
        assertEquals(listOf("old", "fresh"), door.credentialsUsed)
        assertTrue(debug.any { it.contains("凭证已更新后重试未收到响应") })
        assertTrue(debug.any { it.contains("second transceive failed") })
    }

    @Test
    fun failureBeforeAnyRefreshStillPropagatesTransportException() {
        val failure = IOException("first transceive failed")
        val door = ScriptedDoor()
        repeat(3) { door.fail(failure) }
        val debug = mutableListOf<String>()

        val thrown = assertThrows(IOException::class.java) {
            runSession(door, debug = debug) { _, _ -> error("refresh must not run") }
        }

        assertSame(failure, thrown)
        assertTrue(debug.none { it.contains("凭证已更新后重试未收到响应") })
    }

    @Test
    fun lockProvidedKeySuccessDoesNotCallOnlineRefreshAgain() {
        val stale = DoorResponse(0, 0, 0, 27, rawText("update key"), true, "lock-key", false)
        val door = ScriptedDoor()
        door.responses += stale
        door.replies.addLast(Reply.Response(stale))
        door.response(0, success = true)
        val calls = mutableListOf<Pair<Int, String?>>()

        val outcome = runSession(door) { code, key ->
            calls += code to key
            "lock-key"
        }

        assertEquals(0, outcome.response.resultCode)
        assertTrue(outcome.refreshedCredential)
        assertEquals(listOf(27 to "lock-key"), calls)
        assertEquals(listOf("old", "lock-key"), door.credentialsUsed)
    }

    @Test
    fun failedLockKeyRetryFallsBackOnlineAndCanSucceed() {
        val stale = DoorResponse(0, 0, 0, 27, rawText("update key"), true, "lock-key", false)
        val door = ScriptedDoor()
        door.responses += stale
        door.replies.addLast(Reply.Response(stale))
        door.response(1, success = false) // lock-key retry rejected
        door.response(0, success = true) // online refreshed retry succeeds
        val calls = mutableListOf<Pair<Int, String?>>()

        val outcome = runSession(door) { code, key ->
            calls += code to key
            if (key != null) "lock-key" else "online-key"
        }

        assertEquals(0, outcome.response.resultCode)
        assertTrue(outcome.refreshedCredential)
        assertNull(outcome.staleRefreshError)
        assertEquals(listOf(27 to "lock-key", 27 to null), calls)
        assertEquals(listOf("old", "lock-key", "online-key"), door.credentialsUsed)
    }

    @Test
    fun lockKeyTransportFailureAlsoFallsBackOnline() {
        val stale = DoorResponse(0, 0, 0, 27, rawText("update key"), true, "lock-key", false)
        val door = ScriptedDoor()
        door.responses += stale
        door.replies.addLast(Reply.Response(stale))
        repeat(3) { door.fail(IOException("tag lost")) }
        door.response(0, success = true)
        val calls = mutableListOf<Pair<Int, String?>>()

        val outcome = runSession(door) { code, key ->
            calls += code to key
            if (key != null) "lock-key" else "online-key"
        }

        assertEquals(0, outcome.response.resultCode)
        assertTrue(outcome.refreshedCredential)
        assertEquals(listOf(27 to "lock-key", 27 to null), calls)
    }

    @Test
    fun failedLockKeyRetryAndOnlineRefreshKeepOriginalCode27AndCause() {
        val stale = DoorResponse(0, 0, 0, 27, rawText("update key"), true, "lock-key", false)
        val door = ScriptedDoor()
        door.responses += stale
        door.replies.addLast(Reply.Response(stale))
        door.response(27, success = false)
        val refreshFailure = IllegalStateException("online refresh failed")
        val debug = mutableListOf<String>()

        val outcome = runSession(door, debug = debug) { code, key ->
            if (code == 27 && key != null) "lock-key" else throw refreshFailure
        }

        assertEquals(27, outcome.response.resultCode)
        assertNull(outcome.response.updatedCredentialHex)
        assertEquals(stale.copy(updatedCredentialHex = null), outcome.response)
        assertTrue(outcome.refreshedCredential)
        val error = outcome.staleRefreshError
        assertTrue(error is LocalizedIOException)
        assertSame(refreshFailure, error!!.cause)
        assertTrue(debug.any { it.contains("门锁下发密钥重试失败，在线刷新也失败") })
    }

    @Test
    fun onlineRefreshCaptchaFailureStaysCaptchaExceptionForExistingUiClassification() {
        val stale = DoorResponse(0, 0, 0, 27, rawText("update key"), true, "lock-key", false)
        val door = ScriptedDoor()
        door.responses += stale
        door.replies.addLast(Reply.Response(stale))
        door.response(27, success = false)
        val captcha = DoorCaptchaRequiredException("需要验证码")

        val outcome = runSession(door) { code, key ->
            if (code == 27 && key != null) "lock-key" else throw captcha
        }

        assertEquals(27, outcome.response.resultCode)
        assertNull(outcome.response.updatedCredentialHex)
        assertEquals(stale.copy(updatedCredentialHex = null), outcome.response)
        assertSame(captcha, outcome.staleRefreshError)
    }

    @Test
    fun rejectedOnlineRetryRetainsCode27AndRefreshedContext() {
        val stale = DoorResponse(0, 0, 0, 27, rawText("update key"), true, "lock-key", false)
        val door = ScriptedDoor()
        door.responses += stale
        door.replies.addLast(Reply.Response(stale))
        door.response(27, success = false)
        door.response(1, success = false)

        val outcome = runSession(door) { _, key -> if (key != null) "lock-key" else "online-key" }

        assertEquals(27, outcome.response.resultCode)
        assertNull(outcome.response.updatedCredentialHex)
        assertEquals(stale.copy(updatedCredentialHex = null), outcome.response)
        assertTrue(outcome.refreshedCredential)
        assertNull(outcome.staleRefreshError)
        assertEquals(listOf("old", "lock-key", "online-key"), door.credentialsUsed)
    }

    @Test
    fun transportFailureAfterOnlineRetryReportsSpecificRetryContext() {
        val stale = DoorResponse(0, 0, 0, 27, rawText("update key"), true, "lock-key", false)
        val door = ScriptedDoor()
        door.responses += stale
        door.replies.addLast(Reply.Response(stale))
        door.response(27, success = false)
        val retryFailure = IOException("online retry lost tag")
        repeat(3) { door.fail(retryFailure) }
        val debug = mutableListOf<String>()

        val outcome = runSession(door, debug = debug) { _, key ->
            if (key != null) "lock-key" else "online-key"
        }

        assertEquals(27, outcome.response.resultCode)
        assertNull(outcome.response.updatedCredentialHex)
        assertEquals(stale.copy(updatedCredentialHex = null), outcome.response)
        assertTrue(outcome.refreshedCredential)
        val error = outcome.staleRefreshError
        assertTrue(error is LocalizedIOException)
        assertSame(retryFailure, error!!.cause)
        assertTrue(debug.any { it.contains("重试失败") || it.contains("IOException") })
    }
}
