package com.nkyuu.dooropener

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** BLE-01 (scan selection + platform error code propagation). */
class BleScanPolicyTest {
    private val blankAddressPolicy = BleScanPolicy(
        configuredDeviceId = 12,
        targetAddress = "",
        targetName = "XN-12"
    )

    @Test
    fun blankAddressAllowsOnlyParsedIdEqualityNotNameSubstring() {
        assertTrue(blankAddressPolicy.isExactMatch("XN-12", "AA", 12))
        assertFalse(blankAddressPolicy.isExactMatch("XN-120", "AA", 120))
        assertFalse(blankAddressPolicy.isExactMatch("aux-XN-12", "BB", null))
        assertFalse(blankAddressPolicy.isExactMatch("XN-120", "CC", null))
    }

    @Test
    fun blankAddressRejectsFallbackServiceCarryingAnotherParsedId() {
        assertFalse(blankAddressPolicy.acceptsFallback(hasTargetService = true, advertisedDeviceId = 77))
        assertTrue(blankAddressPolicy.acceptsFallback(hasTargetService = true, advertisedDeviceId = null))
        assertFalse(blankAddressPolicy.acceptsFallback(hasTargetService = false, advertisedDeviceId = null))
    }

    @Test
    fun nonblankAddressKeepsOriginalNameAndServiceFallbackPolicy() {
        val policy = BleScanPolicy(
            configuredDeviceId = 12,
            targetAddress = "AABBCCDDEEFF",
            targetName = "XN-12"
        )
        assertTrue(policy.isExactMatch("AB-CD", "AABBCCDDEEFF", null))
        assertTrue(policy.isExactMatch("XN-120", "OTHER", 120))
        assertTrue(policy.acceptsFallback(hasTargetService = true, advertisedDeviceId = 77))
    }

    @Test
    fun scanFailureMessageCarriesPlatformCodeAndStage() {
        for (code in listOf(1, 2, 3, 100)) {
            val error = assertThrows(DoorBleException::class.java) {
                resolveScanDevice<String>(failureCode = code, found = "found", fallback = "fallback")
            }
            val message = error.message.orEmpty()
            assertTrue(message.contains("扫描阶段"))
            assertTrue(message.contains("平台错误码=$code"))
            assertFalse(message.startsWith("未找到门锁蓝牙设备"))
        }
    }

    @Test
    fun successfulScanStillPrefersFoundThenFallbackAndIgnoresNoFailure() {
        assertEquals("found", resolveScanDevice<String>(null, "found", "fallback"))
        assertEquals("fallback", resolveScanDevice<String>(null, null, "fallback"))
        assertNull(resolveScanDevice<String>(null, null, null))
    }
}
