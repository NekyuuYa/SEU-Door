package com.nkyuu.dooropener

/** Account matching errors require different guidance from password failures. */
internal fun alipayAccountMatchMessage(serverMessage: String?): ResText? = when (serverMessage) {
    "error_invalid_openid", "openid错误" -> resText(R.string.err_alipay_account_match, serverMessage)
    else -> null
}
