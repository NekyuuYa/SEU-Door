package com.nkyuu.dooropener

/**
 * CRC 无效的响应即使携带链式密钥也不得落盘；仅在 crcValid == true 时返回待持久化密钥。
 */
internal fun nfcCredentialPersistenceTarget(response: DoorResponse): String? =
    if (response.crcValid == true) response.updatedCredentialHex else null
