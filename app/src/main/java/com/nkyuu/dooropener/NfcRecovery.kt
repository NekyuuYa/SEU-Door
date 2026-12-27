package com.nkyuu.dooropener

import java.util.concurrent.TimeoutException

/**
 * 失败恢复：反复 toggle ReaderMode 并等待重新发现标签。
 * 每轮超时与最终耗尽都会写入诊断日志，便于定位“不残留 Busy 但也没拿到标签”的现场。
 */
internal fun <T : Any> awaitRecoveryRounds(
    rounds: Int,
    isCurrent: () -> Boolean,
    isResumed: () -> Boolean,
    toggle: () -> Unit,
    enable: () -> Unit,
    await: () -> T?,
    log: (String) -> Unit
): T? {
    repeat(rounds) { round ->
        if (!isCurrent() || !isResumed()) return null
        toggle()
        if (!isCurrent() || !isResumed()) return null
        enable()
        try {
            return await()
        } catch (_: TimeoutException) {
            log("recovery timeout round=${round + 1}/$rounds")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        }
    }
    log("recovery exhausted after $rounds rounds")
    return null
}
