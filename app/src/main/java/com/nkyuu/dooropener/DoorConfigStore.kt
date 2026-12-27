package com.nkyuu.dooropener

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

class DoorConfigStore(context: Context) {

    private val preferences: SharedPreferences =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val cipher = DoorConfigCipher()
    private val writer = CredentialWriter({ readSnapshot(migrate = false) }, ::writeSnapshot)

    fun load(): DoorCredentialSnapshot? = synchronized(snapshotLock) {
        readSnapshot(migrate = true)
    }

    private fun readSnapshot(migrate: Boolean): DoorCredentialSnapshot? {
        val encrypted = preferences.getString(KEY_ENCRYPTED_SNAPSHOT, null)
        if (!encrypted.isNullOrBlank()) {
            return runCatching { decodeEncryptedSnapshot(encrypted) }.getOrNull()
        }

        val legacy = loadLegacySnapshot() ?: return null
        if (!migrate) return legacy
        return runCatching { writer.save(legacy) }.getOrDefault(legacy)
    }

    fun save(snapshot: DoorCredentialSnapshot) {
        writer.save(snapshot)
    }

    fun saveIfCurrent(expected: DoorCredentialSnapshot, fresh: DoorCredentialSnapshot) =
        writer.updateIfCurrent(expected) { fresh }

    private fun writeSnapshot(normalized: DoorCredentialSnapshot) {
        val json = JSONObject()
            .put(KEY_SERVER_URL, normalized.serverUrl)
            .put(KEY_AUTH_SERVER_URL, normalized.authServerUrl)
            .put(KEY_PHONE, normalized.phone)
            .put(KEY_PASSWORD, normalized.password)
            .put(KEY_USER_ID, normalized.userId)
            .put(KEY_IDENTITY_CODE, normalized.identityCode)
            .put(KEY_PROJECT_ID, normalized.projectId)
            .put(KEY_APP_ID, normalized.appId)
            .put(KEY_DEVICE_ID, normalized.deviceId)
            .put(KEY_CREDENTIAL_ID, normalized.credentialId)
            .put(KEY_BLE_MAC, normalized.bleMac)
            .put(KEY_CREDENTIAL, normalized.credentialHex)
            .put(KEY_SESSION_SECRET, normalized.sessionSecret)
            .put(KEY_UPDATED_AT, normalized.updatedAt)

        preferences.edit()
            .putString(KEY_ENCRYPTED_SNAPSHOT, cipher.encrypt(json.toString()))
            .apply()
        clearLegacyKeys()
    }

    fun updateCredential(expected: DoorCredentialSnapshot, credentialHex: String) =
        writer.updateCredential(expected, credentialHex)

    fun hasUsableCredential(): Boolean {
        return load()?.hasOfflineCredential() == true
    }

    private fun decodeEncryptedSnapshot(encrypted: String): DoorCredentialSnapshot {
        val json = JSONObject(cipher.decrypt(encrypted))
        val credential = json.optString(KEY_CREDENTIAL).uppercase()
        if (credential.isNotEmpty() && !credential.matches(Regex("^[0-9A-F]{64}$"))) {
            throw LocalizedIOException(rawText("本地凭证无效"))
        }

        return DoorCredentialSnapshot(
            serverUrl = json.optString(KEY_SERVER_URL, DoorApi.DEFAULT_SERVER_URL),
            authServerUrl = json.optString(KEY_AUTH_SERVER_URL, DoorApi.DEFAULT_AUTH_SERVER_URL),
            phone = json.optString(KEY_PHONE),
            password = json.optString(KEY_PASSWORD),
            userId = json.optString(KEY_USER_ID),
            identityCode = json.optString(KEY_IDENTITY_CODE),
            projectId = json.optInt(KEY_PROJECT_ID, DoorApi.PROJECT_ID),
            appId = json.optInt(KEY_APP_ID, DoorApi.APP_ID),
            deviceId = json.optInt(KEY_DEVICE_ID),
            credentialId = json.optString(KEY_CREDENTIAL_ID),
            bleMac = json.optString(KEY_BLE_MAC),
            credentialHex = credential,
            sessionSecret = json.optString(KEY_SESSION_SECRET),
            updatedAt = json.optLong(KEY_UPDATED_AT)
        )
    }

    private fun loadLegacySnapshot(): DoorCredentialSnapshot? {
        val credential = preferences.getString(KEY_CREDENTIAL, null)
            ?.uppercase()
            ?.takeIf { it.matches(Regex("^[0-9A-F]{64}$")) }
            ?: return null
        val serverUrl = preferences.getString(KEY_SERVER_URL, null)
            ?.takeIf { it.isNotBlank() }
            ?: DoorApi.DEFAULT_SERVER_URL

        return DoorCredentialSnapshot(
            serverUrl = serverUrl,
            authServerUrl = DoorApi.DEFAULT_AUTH_SERVER_URL,
            phone = preferences.getString(KEY_PHONE, "").orEmpty(),
            password = preferences.getString(KEY_PASSWORD, "").orEmpty(),
            userId = preferences.getString(KEY_USER_ID, "").orEmpty(),
            identityCode = preferences.getString(KEY_IDENTITY_CODE, "").orEmpty(),
            projectId = DoorApi.PROJECT_ID,
            appId = DoorApi.APP_ID,
            deviceId = preferences.getInt(KEY_DEVICE_ID, 0),
            credentialId = preferences.getString(KEY_CREDENTIAL_ID, "").orEmpty(),
            bleMac = preferences.getString(KEY_BLE_MAC, "").orEmpty(),
            credentialHex = credential,
            sessionSecret = "",
            updatedAt = preferences.getLong(KEY_UPDATED_AT, 0L)
        )
    }

    private fun clearLegacyKeys() {
        preferences.edit()
            .remove(KEY_SERVER_URL)
            .remove(KEY_AUTH_SERVER_URL)
            .remove(KEY_PHONE)
            .remove(KEY_PASSWORD)
            .remove(KEY_USER_ID)
            .remove(KEY_IDENTITY_CODE)
            .remove(KEY_PROJECT_ID)
            .remove(KEY_APP_ID)
            .remove(KEY_DEVICE_ID)
            .remove(KEY_CREDENTIAL_ID)
            .remove(KEY_BLE_MAC)
            .remove(KEY_CREDENTIAL)
            .remove(KEY_SESSION_SECRET)
            .remove(KEY_UPDATED_AT)
            .apply()
    }

    companion object {
        private const val PREF_NAME = "door_credentials"
        private const val KEY_ENCRYPTED_SNAPSHOT = "encrypted_snapshot"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_AUTH_SERVER_URL = "auth_server_url"
        private const val KEY_PHONE = "phone"
        private const val KEY_PASSWORD = "password"
        private const val KEY_USER_ID = "user_id"
        private const val KEY_IDENTITY_CODE = "identity_code"
        private const val KEY_PROJECT_ID = "project_id"
        private const val KEY_APP_ID = "app_id"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_CREDENTIAL_ID = "credential_id"
        private const val KEY_BLE_MAC = "ble_mac"
        private const val KEY_CREDENTIAL = "credential_hex"
        private const val KEY_SESSION_SECRET = "session_secret"
        private const val KEY_UPDATED_AT = "updated_at"
    }
}

// Every activity uses the same preferences entry, including during legacy migration.
private val snapshotLock = Any()

internal class CredentialWriter(
    private val read: () -> DoorCredentialSnapshot?,
    private val write: (DoorCredentialSnapshot) -> Unit
) {
    fun save(snapshot: DoorCredentialSnapshot) = synchronized(snapshotLock) {
        publish(snapshot, read())
    }

    fun updateCredential(expected: DoorCredentialSnapshot, credentialHex: String): DoorCredentialSnapshot? {
        if (!credentialHex.matches(Regex("^[0-9A-F]{64}$", RegexOption.IGNORE_CASE))) return null
        return updateIfCurrent(expected) {
            it.copy(credentialHex = credentialHex, updatedAt = System.currentTimeMillis())
        }
    }

    fun updateIfCurrent(
        expected: DoorCredentialSnapshot,
        update: (DoorCredentialSnapshot) -> DoorCredentialSnapshot
    ): DoorCredentialSnapshot? = synchronized(snapshotLock) {
        val current = read() ?: return null
        if (current.userId != expected.userId ||
            current.deviceId != expected.deviceId ||
            current.updatedAt != expected.updatedAt
        ) return null
        publish(update(current), current)
    }

    private fun publish(snapshot: DoorCredentialSnapshot, current: DoorCredentialSnapshot?): DoorCredentialSnapshot {
        val revision = if (current == null || snapshot.updatedAt > current.updatedAt) {
            snapshot.updatedAt
        } else {
            Math.addExact(current.updatedAt, 1L)
        }
        return snapshot.copy(credentialHex = snapshot.credentialHex.uppercase(), updatedAt = revision).also(write)
    }
}

data class DoorCredentialSnapshot(
    val serverUrl: String,
    val authServerUrl: String,
    val phone: String,
    val password: String,
    val userId: String,
    val identityCode: String,
    val projectId: Int,
    val appId: Int,
    val deviceId: Int,
    val credentialId: String,
    val bleMac: String,
    val credentialHex: String,
    val sessionSecret: String,
    val updatedAt: Long
)

fun DoorCredentialSnapshot.hasOfflineCredential(): Boolean {
    return credentialHex.matches(Regex("^[0-9A-F]{64}$", RegexOption.IGNORE_CASE))
}

fun DoorCredentialSnapshot.requiresDigitalCredentialActivation(): Boolean {
    return deviceId > 0 && credentialHex.isBlank() && sessionSecret.isNotBlank()
}
