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
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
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
    val dynamicColorEnabled: Boolean = false,
    val lastSyncUtc: String? = null,
) {
    val isAuthenticated: Boolean
        get() = serverUrl.isNotBlank() && bearerToken.isNotBlank()
}

@Singleton
class SecureAuthStore @Inject constructor(
    private val dataStore: DataStore<Preferences>,
    private val crypto: StringCipher,
    private val logger: AppLogger,
) {
    private val decryptLock = Any()
    private var lastUrlCiphertext: String? = null
    private var lastTokenCiphertext: String? = null

    @Volatile
    private var cachedServerUrl: String = ""

    @Volatile
    private var cachedBearerToken: String = ""

    private fun decryptCachedUrl(ciphertext: String?): String = synchronized(decryptLock) {
        if (ciphertext == null) {
            lastUrlCiphertext = null
            cachedServerUrl = ""
            return ""
        }
        if (ciphertext != lastUrlCiphertext) {
            cachedServerUrl = crypto.decrypt(ciphertext).orEmpty()
            lastUrlCiphertext = ciphertext
        }
        cachedServerUrl
    }

    private fun decryptCachedToken(ciphertext: String?): String = synchronized(decryptLock) {
        if (ciphertext == null) {
            lastTokenCiphertext = null
            cachedBearerToken = ""
            return ""
        }
        if (ciphertext != lastTokenCiphertext) {
            cachedBearerToken = crypto.decrypt(ciphertext).orEmpty()
            lastTokenCiphertext = ciphertext
        }
        cachedBearerToken
    }

    val sessionFlow: Flow<AuthSession> = dataStore.data.map { prefs ->
        val decryptedUrl = decryptCachedUrl(prefs[KEY_SERVER_URL_ENC])
        val decryptedToken = decryptCachedToken(prefs[KEY_TOKEN_ENC])
        AuthSession(
            serverUrl = decryptedUrl,
            bearerToken = decryptedToken,
            tokenId = prefs[KEY_TOKEN_ID] ?: 0L,
            deviceName = prefs[KEY_DEVICE_NAME].orEmpty(),
            expiresAt = prefs[KEY_EXPIRES_AT].orEmpty(),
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
        val encrypted = crypto.encrypt(normalized)
        synchronized(decryptLock) {
            cachedServerUrl = normalized
            lastUrlCiphertext = encrypted
        }
        dataStore.edit { prefs ->
            prefs[KEY_SERVER_URL_ENC] = encrypted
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
        val encryptedUrl = crypto.encrypt(normalized)
        val encryptedToken = crypto.encrypt(bearerToken)
        synchronized(decryptLock) {
            cachedServerUrl = normalized
            lastUrlCiphertext = encryptedUrl
            cachedBearerToken = bearerToken
            lastTokenCiphertext = encryptedToken
        }
        dataStore.edit { prefs ->
            prefs[KEY_SERVER_URL_ENC] = encryptedUrl
            prefs[KEY_TOKEN_ENC] = encryptedToken
            prefs[KEY_TOKEN_ID] = tokenId
            prefs[KEY_DEVICE_NAME] = deviceName
            prefs[KEY_EXPIRES_AT] = expiresAt
        }
        logger.i("Auth", "Saved encrypted credentials for ${LogRedactor.formatHostOnly(normalized)} (tokenId=$tokenId)")
    }

    suspend fun updateLastSyncUtc(utcIso: String) {
        dataStore.edit { prefs ->
            prefs[KEY_LAST_SYNC_UTC] = utcIso
        }
    }

    suspend fun setDynamicColorEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_DYNAMIC_COLOR] = enabled
        }
    }

    suspend fun clearTokenOnly() {
        synchronized(decryptLock) {
            cachedBearerToken = ""
            lastTokenCiphertext = null
        }
        dataStore.edit { prefs ->
            prefs.remove(KEY_TOKEN_ENC)
            prefs.remove(KEY_TOKEN_ID)
            prefs.remove(KEY_EXPIRES_AT)
        }
        logger.i("Auth", "Cleared stored session token")
    }

    companion object {
        private val KEY_SERVER_URL_ENC = stringPreferencesKey("server_url_enc")
        private val KEY_TOKEN_ENC = stringPreferencesKey("bearer_token_enc")
        private val KEY_TOKEN_ID = longPreferencesKey("token_id")
        private val KEY_DEVICE_NAME = stringPreferencesKey("device_name")
        private val KEY_EXPIRES_AT = stringPreferencesKey("expires_at")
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

/** Provides the on-disk DataStore that [SecureAuthStore] reads and writes. */
@Module
@InstallIn(SingletonComponent::class)
object AuthStoreModule {

    @Provides
    @Singleton
    fun provideAuthDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        context.authDataStore
}
