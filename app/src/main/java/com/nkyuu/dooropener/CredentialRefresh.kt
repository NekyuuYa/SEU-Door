package com.nkyuu.dooropener

/**
 * 先用缓存 sessionSecret 刷新凭证，失败且保存了密码时回落到完整登录。
 * 若回落也失败，终态异常保留回落异常，并把首次刷新异常挂在 suppressed 中，
 * 避免定位问题时丢失“为什么进入密码回落”的原始原因。
 */
internal fun <T> runWithPasswordFallback(
    hasPassword: Boolean,
    refresh: () -> T,
    passwordFallback: () -> T
): T {
    return try {
        refresh()
    } catch (refreshFailure: Exception) {
        if (!hasPassword) throw refreshFailure
        try {
            passwordFallback()
        } catch (fallbackFailure: Exception) {
            fallbackFailure.addSuppressed(refreshFailure)
            throw fallbackFailure
        }
    }
}
