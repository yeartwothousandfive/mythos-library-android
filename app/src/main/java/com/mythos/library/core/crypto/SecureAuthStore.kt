package com.mythos.library.core.crypto

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.logging.LogRedactor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

private val Context.authDataStore: DataStore<Preferences> by preferencesDataStore(name = "mythos_secure_auth")

data class AuthSession(
    val serverUrl: String = "",
    val bearerToken: String = "",
    val tokenId: Long = 0L,
    val deviceName: String = "",
    val expiresAt: String = "",
    val biometricLockEnabled: Boolean = false,
    val dynamicColorEnabled: Boolean = false,
    val lastSyncUtc: String? = null,
) {
    val isAuthenticated: Boolean
        get() = serverUrl.isNotBlank() && bearerToken.isNotBlank()
}

@Singleton
class SecureAuthStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val crypto: KeystoreCrypto,
    private val logger: AppLogger,
) {
    @Volatile
    private var cachedServerUrl: String = ""

    @Volatile
    private var cachedBearerToken: String = ""

    val sessionFlow: Flow<AuthSession> = context.authDataStore.data.map { prefs ->
        val decryptedUrl = prefs[KEY_SERVER_URL_ENC]?.let(crypto::decrypt).orEmpty()
        val decryptedToken = prefs[KEY_TOKEN_ENC]?.let(crypto::decrypt).orEmpty()
        cachedServerUrl = decryptedUrl
        cachedBearerToken = decryptedToken
        AuthSession(
            serverUrl = decryptedUrl,
            bearerToken = decryptedToken,
            tokenId = prefs[KEY_TOKEN_ID] ?: 0L,
            deviceName = prefs[KEY_DEVICE_NAME].orEmpty(),
            expiresAt = prefs[KEY_EXPIRES_AT].orEmpty(),
            biometricLockEnabled = prefs[KEY_BIOMETRIC_ENABLED] ?: false,
            dynamicColorEnabled = prefs[KEY_DYNAMIC_COLOR] ?: false,
            lastSyncUtc = prefs[KEY_LAST_SYNC_UTC],
        )
    }

    suspend fun currentSession(): AuthSession = sessionFlow.first()

    fun snapshotServerUrl(): String = cachedServerUrl

    fun snapshotBearerToken(): String = cachedBearerToken

    suspend fun saveServerUrl(rawUrl: String): String {
        val normalized = normalizeServerUrl(rawUrl)
            ?: throw IllegalArgumentException("Please enter a valid http(s) server URL.")
        cachedServerUrl = normalized
        context.authDataStore.edit { prefs ->
            prefs[KEY_SERVER_URL_ENC] = crypto.encrypt(normalized)
        }
        logger.i("Auth", "Saved server URL ${LogRedactor.formatHostOnly(normalized)}")
        return normalized
    }

    suspend fun saveCredentials(
        serverUrl: String,
        bearerToken: String,
        tokenId: Long,
        deviceName: String,
        expiresAt: String,
    ) {
        val normalized = normalizeServerUrl(serverUrl)
            ?: throw IllegalArgumentException("Invalid server URL.")
        cachedServerUrl = normalized
        cachedBearerToken = bearerToken
        context.authDataStore.edit { prefs ->
            prefs[KEY_SERVER_URL_ENC] = crypto.encrypt(normalized)
            prefs[KEY_TOKEN_ENC] = crypto.encrypt(bearerToken)
            prefs[KEY_TOKEN_ID] = tokenId
            prefs[KEY_DEVICE_NAME] = deviceName
            prefs[KEY_EXPIRES_AT] = expiresAt
        }
        logger.i("Auth", "Saved encrypted credentials for ${LogRedactor.formatHostOnly(normalized)} (tokenId=$tokenId)")
    }

    suspend fun updateLastSyncUtc(utcIso: String) {
        context.authDataStore.edit { prefs ->
            prefs[KEY_LAST_SYNC_UTC] = utcIso
        }
    }

    suspend fun setBiometricLockEnabled(enabled: Boolean) {
        context.authDataStore.edit { prefs ->
            prefs[KEY_BIOMETRIC_ENABLED] = enabled
        }
    }

    suspend fun setDynamicColorEnabled(enabled: Boolean) {
        context.authDataStore.edit { prefs ->
            prefs[KEY_DYNAMIC_COLOR] = enabled
        }
    }

    suspend fun clearTokenOnly() {
        cachedBearerToken = ""
        context.authDataStore.edit { prefs ->
            prefs.remove(KEY_TOKEN_ENC)
            prefs.remove(KEY_TOKEN_ID)
            prefs.remove(KEY_EXPIRES_AT)
        }
        logger.i("Auth", "Cleared stored session token")
    }

    suspend fun clearAll() {
        cachedServerUrl = ""
        cachedBearerToken = ""
        context.authDataStore.edit { it.clear() }
        logger.i("Auth", "Cleared all stored auth preferences")
    }

    companion object {
        private val KEY_SERVER_URL_ENC = stringPreferencesKey("server_url_enc")
        private val KEY_TOKEN_ENC = stringPreferencesKey("bearer_token_enc")
        private val KEY_TOKEN_ID = longPreferencesKey("token_id")
        private val KEY_DEVICE_NAME = stringPreferencesKey("device_name")
        private val KEY_EXPIRES_AT = stringPreferencesKey("expires_at")
        private val KEY_BIOMETRIC_ENABLED = booleanPreferencesKey("biometric_lock_enabled")
        private val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color_enabled")
        private val KEY_LAST_SYNC_UTC = stringPreferencesKey("last_sync_utc")

        /**
         * Normalizes user-entered server URLs:
         * - Trims whitespace and trailing slashes
         * - Prepends https:// when scheme is omitted (or http:// for localhost/10.0.2.2)
         * - Rejects non-http(s) schemes, empty hosts, or embedded credentials
         */
        fun normalizeServerUrl(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null

            val withScheme = if (trimmed.contains("://")) {
                trimmed
            } else {
                val lower = trimmed.lowercase()
                val isLocal = lower.startsWith("localhost") ||
                    lower.startsWith("127.0.0.1") ||
                    lower.startsWith("10.0.2.2")
                if (isLocal) "http://$trimmed" else "https://$trimmed"
            }

            val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "https" && scheme != "http") return null
            if (uri.userInfo != null) return null
            val host = uri.host ?: return null
            if (host.isBlank()) return null

            val portPart = if (uri.port != -1) ":${uri.port}" else ""
            val cleanPath = uri.rawPath.orEmpty().trimEnd('/')
            return "$scheme://$host$portPart$cleanPath"
        }
    }
}
