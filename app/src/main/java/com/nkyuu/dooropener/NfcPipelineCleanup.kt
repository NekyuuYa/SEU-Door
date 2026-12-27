package com.nkyuu.dooropener

import java.util.concurrent.atomic.AtomicBoolean

/**
 * NFC 流水线 finally 收尾：old worker 只释放自己持有的 busy 锁；
 * pending 与 UI Busy 展示必须仍属于当前 generation，避免被抢占的旧任务清掉新任务状态。
 */
internal fun releaseNfcPipeline(
    claimedBusy: Boolean,
    generation: Long,
    currentGeneration: () -> Long,
    busy: AtomicBoolean,
    pending: AtomicBoolean,
    postUi: (Runnable) -> Unit,
    clearBusyUi: () -> Unit
) {
    if (claimedBusy) busy.set(false)
    if (currentGeneration() == generation) {
        pending.set(false)
    }
    if (claimedBusy) {
        postUi(Runnable {
            // 新流水线已接管时，不要把它的 Busy 状态清掉
            if (currentGeneration() == generation) clearBusyUi()
        })
    }
}
