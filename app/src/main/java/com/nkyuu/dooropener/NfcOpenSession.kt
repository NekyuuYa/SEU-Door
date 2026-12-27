package com.nkyuu.dooropener

/**
 * 单次 NFC 会话内“发送开门命令 → 解析响应 → 凭证更新后同会话重发”的纯状态机。
 *
 * 与 Android NfcA 解耦，便于 JVM 单测覆盖：
 *  - 刷新成功后重发通信失败时保留上一轮响应与 refreshed=true（NFC-02）；
 *  - code=27 且门锁下发新链式密钥时先本地重试，失败再回调 (27, null) 走在线刷新（NFC-03）；
 *  - 最终失败仍保留原始 code=27 响应与可操作原因，不塌缩成泛化传输错误。
 */
internal fun runNfcOpenRounds(
    deviceId: Int,
    initialCredentialHex: String,
    maxRounds: Int,
    attemptsForRound: (round: Int) -> Int,
    buildCommand: (credentialHex: String) -> ByteArray,
    transceive: (command: ByteArray, round: Int, attempt: Int) -> ByteArray,
    parseResponse: (frame: ByteArray) -> DoorResponse,
    isAborted: () -> Boolean,
    onStaleCredential: ((resultCode: Int, lockProvidedKeyHex: String?) -> String)?,
    debug: (String) -> Unit,
    sleep: () -> Unit
): NfcOpenOutcome {
    var currentCredential = initialCredentialHex
    var refreshed = false
    var staleRefreshError: Exception? = null
    var lockKeyRetryPending = false
    var lockKeyResponse: DoorResponse? = null
    var outcome: NfcOpenOutcome? = null
    var priorResponse: DoorResponse? = null

    round@ for (round in 0 until maxRounds) {
        if (isAborted()) throw NfcAbortedException()

        fun retryOnlineAfterLockKeyFailure(): Boolean {
            return try {
                currentCredential = onStaleCredential!!.invoke(27, null)
                lockKeyRetryPending = false
                refreshed = true
                debug("门锁下发密钥重试失败，回退在线刷新后重试")
                true
            } catch (e: Exception) {
                staleRefreshError = if (e is DoorCaptchaRequiredException) {
                    e
                } else {
                    LocalizedIOException(
                        rawText(
                            "门锁下发密钥重试失败，在线刷新也失败（%1\$s）",
                            e.javaClass.simpleName
                        ),
                        e
                    )
                }
                debug(
                    "门锁下发密钥重试失败，在线刷新也失败 " +
                        "${e.javaClass.simpleName}:${e.message}"
                )
                outcome = NfcOpenOutcome(
                    deviceId,
                    lockKeyResponse!!.copy(updatedCredentialHex = null),
                    refreshed,
                    staleRefreshError
                )
                false
            }
        }

        val attempts = attemptsForRound(round)
        val command = buildCommand(currentCredential)
        debug("devId=$deviceId 轮次=${round + 1} 发送(${command.size}B)=${command.toHexCompact()}")

        var decoded: DoorResponse? = null
        var lastErr: Exception? = null
        var attempt = 0
        while (decoded == null && attempt < attempts) {
            if (isAborted()) throw NfcAbortedException()
            attempt++
            try {
                val resp = transceive(command, round, attempt)
                debug("响应 轮次=${round + 1}#${attempt}(${resp.size}B)=${resp.toHexCompact()}")
                if (resp.size >= 4 && resp[0] == DoorCrypto.FRAME_HEADER) {
                    decoded = parseResponse(resp)
                } else {
                    debug("响应 轮次=${round + 1}#${attempt} 非B1帧，重试")
                }
            } catch (e: Exception) {
                lastErr = e
                debug("发送 轮次=${round + 1}#${attempt} 失败 ${e.javaClass.simpleName}:${e.message}")
            }
            if (decoded == null && attempt < attempts) {
                sleep()
            }
        }

        if (decoded == null) {
            val retryError = lastErr
                ?: LocalizedIOException(rawText("门锁未返回有效响应"))
            if (lockKeyRetryPending && lockKeyResponse != null && onStaleCredential != null) {
                if (retryOnlineAfterLockKeyFailure()) continue@round
                break@round
            }
            if (lockKeyResponse != null && refreshed) {
                staleRefreshError = LocalizedIOException(
                    rawText(
                        "门锁下发密钥重试失败，在线刷新后的重试失败（%1\$s）",
                        retryError.javaClass.simpleName
                    ),
                    retryError
                )
                outcome = NfcOpenOutcome(
                    deviceId,
                    lockKeyResponse!!.copy(updatedCredentialHex = null),
                    refreshed,
                    staleRefreshError
                )
                break@round
            }
            if (refreshed && priorResponse != null) {
                debug(
                    "凭证已更新后重试未收到响应，保留上一轮结果 " +
                        "${lastErr?.javaClass?.simpleName}:${lastErr?.message}"
                )
                outcome = NfcOpenOutcome(deviceId, priorResponse, refreshed, staleRefreshError)
                break@round
            }
            throw retryError
        }
        val response = decoded
        priorResponse = response

        if (response.isSuccess) {
            outcome = NfcOpenOutcome(deviceId, response, refreshed, staleRefreshError)
            break@round
        }
        if (lockKeyRetryPending && lockKeyResponse != null && onStaleCredential != null) {
            if (retryOnlineAfterLockKeyFailure()) continue@round
            break@round
        }
        if (response.resultCode !in DoorNfcHelper.STALE_CREDENTIAL_CODES ||
            onStaleCredential == null || refreshed
        ) {
            // 保留门锁下发密钥失败后的原始 code=27 响应，避免后续拒绝覆盖来源。
            val terminalResponse = lockKeyResponse?.copy(updatedCredentialHex = null) ?: response
            outcome = NfcOpenOutcome(deviceId, terminalResponse, refreshed, staleRefreshError)
            break@round
        }

        // 3) 凭证过期/落后：先试门锁在响应里直接下发的新链式密钥，否则在线刷新，随后同会话重发
        try {
            val lockProvidedKey = response.resultCode == 27 && response.updatedCredentialHex != null
            if (lockProvidedKey) lockKeyResponse = response
            currentCredential = onStaleCredential(response.resultCode, response.updatedCredentialHex)
            refreshed = true
            lockKeyRetryPending = lockProvidedKey
            debug("凭证已更新 轮次=${round + 1} code=${response.resultCode}，重发开门命令")
        } catch (e: Exception) {
            staleRefreshError = e
            debug(
                "凭证更新失败 轮次=${round + 1} code=${response.resultCode} " +
                    "${e.javaClass.simpleName}:${e.message}"
            )
            outcome = NfcOpenOutcome(deviceId, response, refreshed, staleRefreshError)
            break@round
        }
    }
    return outcome ?: throw LocalizedIOException(rawText("门锁未返回有效响应"))
}
