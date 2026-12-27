package com.nkyuu.dooropener

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 轻量接线契约测试：核心纯逻辑 helper 已有行为单测，这里防止 Android 回调层在后续合并时
 * 把 CRC 守卫、GATT 身份过滤、代次守卫或提交 revision 接线改掉。
 */
class IntegrationContractTest {
    @Test
    fun mainActivityKeepsCrcGuardsAndGuardedRefreshPersistence() {
        val source = productionSource("MainActivity.kt")

        assertTrue(source.contains("if (decoded.crcValid == true) {"))
        assertTrue(
            source.contains(
                "nfcCredentialPersistenceTarget(decoded)?.let { store.updateCredential(exchange, it) }"
            )
        )
        assertTrue(source.contains("if (decoded.crcValid == true && decoded.isSuccess)"))
        assertTrue(Regex("""runWithPasswordFallback\(""").findAll(source).count() >= 2)
        assertTrue(source.contains("store.saveIfCurrent(snapshot, fresh)"))
        assertTrue(source.contains("if (!isCurrent()) return null"))
        assertTrue(source.contains("releaseNfcPipeline("))
        assertTrue(source.contains("awaitRecoveryRounds("))
        assertTrue(source.contains("BleOpenAttempt("))
        assertTrue(Regex("""accountRevision\.commitLogin""").findAll(source).count() >= 3)
        assertTrue(source.contains("if (!isCurrent()) return@runOnUiThread"))
    }

    @Test
    fun bleAndFobCallbacksUseGattIdentityAndOwnershipHandoff() {
        val ble = productionSource("DoorBle.kt")
        assertTrue(ble.contains("ConnectionEvent(gatt, status, newState)"))
        assertTrue(ble.contains("ServiceEvent(gatt, status)"))
        assertTrue(ble.contains("DescriptorEvent(gatt, descriptor.uuid, status)"))
        assertTrue(ble.contains("WriteEvent(gatt, characteristic.uuid, status)"))
        assertTrue(Regex("""NotificationEvent\(\s*gatt,""").containsMatchIn(ble))
        for (queue in listOf("connectionEvents", "serviceEvents", "descriptorEvents", "writeEvents", "notificationEvents")) {
            assertTrue(
                "$queue should poll only its current GATT",
                Regex("""$queue\s*\.pollForGatt\(""").containsMatchIn(ble)
            )
        }
        assertTrue(ble.contains("handoff.publish(gatt)"))
        assertTrue(ble.contains("handoff.expire()"))
        assertTrue(ble.contains("handoff.take()"))

        val fob = productionSource("DoorFob.kt")
        assertTrue(fob.contains("handoff.publish(gatt)"))
        assertTrue(fob.contains("handoff.expire()"))
        assertTrue(fob.contains("handoff.take()"))
    }

    private fun productionSource(name: String): String {
        val relative = "src/main/java/com/nkyuu/dooropener/$name"
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val direct = File(dir, relative)
            if (direct.isFile) return direct.readText()
            val nested = File(dir, "app/$relative")
            if (nested.isFile) return nested.readText()
            dir = dir.parentFile
        }
        error("Could not locate $relative from ${System.getProperty("user.dir")}")
    }
}
