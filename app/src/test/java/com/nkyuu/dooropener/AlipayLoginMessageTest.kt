package com.nkyuu.dooropener

import org.junit.Assert.*
import org.junit.Test

class AlipayLoginMessageTest {
    @Test fun accountMatchFailureHasAnActionableMessageAndKeepsTheServerCode() {
        for (message in listOf("error_invalid_openid", "openid错误")) {
            val text = alipayAccountMatchMessage(message)
            assertNotNull(message, text)
            assertEquals(R.string.err_alipay_account_match, text!!.resId)
            assertEquals(listOf(message), text.formatArgs)
        }
    }

    @Test fun otherErrorsAreNotMisdiagnosedAsAccountMatchingFailures() {
        for (message in listOf(null, "", "连接支付宝超时", "服务器维护中", "error_pass")) {
            assertNull(message, alipayAccountMatchMessage(message))
        }
    }
}
