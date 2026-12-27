package com.nkyuu.dooropener

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** NFC-06: CRC must participate in the response success predicate. */
class DoorCryptoNfcResponseTest {
    private val deviceId = 0x10203040

    @Test
    fun validResponseCrcAllowsSuccessAndKeepsRotatedCredential() {
        val response = DoorCrypto.parseResponse(deviceId, responseFrame(resultCode = 0))

        assertTrue(response.crcValid == true)
        assertTrue(response.isSuccess)
        assertEquals(0, response.resultCode)
        val credential = response.updatedCredentialHex
        assertNotNull(credential)
        assertEquals(64, credential!!.length)
    }

    @Test
    fun resultCode23IsSuccessOnlyWithValidCrc() {
        val valid = DoorCrypto.parseResponse(deviceId, responseFrame(resultCode = 23))
        assertTrue(valid.crcValid == true)
        assertTrue(valid.isSuccess)

        val tampered = DoorCrypto.parseResponse(
            deviceId,
            responseFrame(resultCode = 23).also {
                it[it.lastIndex] = (it.last().toInt() xor 1).toByte()
            }
        )
        assertFalse(tampered.crcValid == true)
        assertFalse(tampered.isSuccess)
    }

    @Test
    fun tamperedCrcKeepsDiagnosticsButIsNeverSuccess() {
        val validFrame = responseFrame(resultCode = 0)
        val valid = DoorCrypto.parseResponse(deviceId, validFrame)
        val tamperedFrame = validFrame.copyOf().also {
            it[it.lastIndex] = (it.last().toInt() xor 0x01).toByte()
        }
        val tampered = DoorCrypto.parseResponse(deviceId, tamperedFrame)

        assertEquals(valid.resultCode, tampered.resultCode)
        assertNull(tampered.updatedCredentialHex)
        assertFalse(tampered.crcValid == true)
        assertFalse(tampered.isSuccess)
    }

    @Test
    fun credentialPersistenceTargetIsBlockedUnlessCrcIsValid() {
        val validFrame = responseFrame(resultCode = 0)
        val valid = DoorCrypto.parseResponse(deviceId, validFrame)
        val tampered = DoorCrypto.parseResponse(
            deviceId,
            validFrame.copyOf().also {
                it[it.lastIndex] = (it.last().toInt() xor 0x01).toByte()
            }
        )

        assertNotNull(valid.updatedCredentialHex)
        assertEquals(valid.updatedCredentialHex, nfcCredentialPersistenceTarget(valid))
        assertNull(nfcCredentialPersistenceTarget(tampered))
    }

    @Test
    fun wrongCommandIdWithValidCrcIsNeverSuccessAndNeverPersistsCredential() {
        val response = DoorCrypto.parseResponse(deviceId, responseFrame(resultCode = 0, commandId = 0x0E))

        assertTrue(response.crcValid == true)
        assertEquals(0x0E, response.commandId)
        assertFalse(response.isSuccess)
        assertNull(response.updatedCredentialHex)
        assertNull(nfcCredentialPersistenceTarget(response))
    }

    @Test
    fun failureFrames24And25NeverExtractOrPersistCredentialBytes() {
        for (code in listOf(24, 25)) {
            val response = DoorCrypto.parseResponse(deviceId, responseFrame(resultCode = code))

            assertTrue(response.crcValid == true)
            assertEquals(code, response.resultCode)
            assertFalse(response.isSuccess)
            assertNull(response.updatedCredentialHex)
            assertNull(nfcCredentialPersistenceTarget(response))
        }
    }

    @Test
    fun resultCode27WithValidCrcAndMatchingCommandStillProvidesCredential() {
        val response = DoorCrypto.parseResponse(deviceId, responseFrame(resultCode = 27))

        assertTrue(response.crcValid == true)
        assertFalse(response.isSuccess)
        assertNotNull(response.updatedCredentialHex)
        assertEquals(response.updatedCredentialHex, nfcCredentialPersistenceTarget(response))
    }

    private fun responseFrame(resultCode: Int, commandId: Byte = 0x0D.toByte()): ByteArray {
        val plainPayload = ByteArray(36).apply {
            this[3] = resultCode.toByte()
            for (index in 4 until size) {
                this[index] = (index - 3).toByte()
            }
        }
        val encryptedPayload = DoorCrypto.rc4Encrypt(plainPayload, DoorCrypto.deriveKey(deviceId))
        return ByteArray(3 + encryptedPayload.size + 1).apply {
            this[0] = DoorCrypto.FRAME_HEADER
            this[1] = commandId
            this[2] = encryptedPayload.size.toByte()
            encryptedPayload.copyInto(this, destinationOffset = 3)
            this[lastIndex] = DoorCrypto.crc8(byteArrayOf(commandId, this[2]) + plainPayload)
        }
    }
}
