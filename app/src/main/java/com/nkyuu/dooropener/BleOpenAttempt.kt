package com.nkyuu.dooropener

import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

internal class BleOpenAttempt(
    deviceId: Int,
    bleMac: String,
    private val busy: AtomicBoolean,
    private val post: (Runnable) -> Unit,
    private val isDestroyed: () -> Boolean,
    private val onIdle: () -> Unit
) {
    private companion object {
        // Share only door keys across activities. The worker holds its key through recreation.
        val activeDoors = Collections.synchronizedSet(mutableSetOf<String>())
    }

    private val key = if (deviceId > 0) {
        "id:$deviceId"
    } else {
        "mac:${bleMac.trim().uppercase().replace(":", "").replace("-", "")}"
    }

    fun tryLaunch(launch: () -> Unit): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        if (!activeDoors.add(key)) {
            busy.set(false)
            return false
        }
        try {
            launch()
        } catch (failure: Throwable) {
            finish()
            throw failure
        }
        return true
    }

    fun postUi(update: () -> Unit) {
        post { if (!isDestroyed()) update() }
    }

    fun finish() {
        activeDoors.remove(key)
        busy.set(false)
        // Another open may claim this activity before the cleanup runs.
        postUi { if (!busy.get()) onIdle() }
    }
}
