package com.mythos.library.core.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.mythos.library.core.logging.AppLogger
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Encrypts and decrypts sensitive strings (such as Bearer tokens and server URLs)
 * using a hardware-backed AES-256-GCM key stored in AndroidKeyStore.
 *
 * The envelope format lives in [AesGcmEnvelope]: a fresh random 12-byte IV per
 * encryption, and a fail-closed null result if the keystore key was invalidated
 * after a restore or credential wipe.
 */
@Singleton
class KeystoreCrypto
    @Inject
    constructor(
        private val logger: AppLogger,
    ) : StringCipher {
        override fun encrypt(plaintext: String): String = AesGcmEnvelope.encrypt(plaintext, getOrCreateKey())

        override fun decrypt(encoded: String): String? =
            runCatching {
                AesGcmEnvelope.decrypt(encoded, getOrCreateKey())
            }.onFailure { err ->
                logger.w("Crypto", "AndroidKeyStore decrypt failed (${err.javaClass.simpleName}: ${err.message})")
            }.getOrNull()

        @Synchronized
        private fun getOrCreateKey(): SecretKey {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing

            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec =
                KeyGenParameterSpec
                    .Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(KEY_SIZE_BITS)
                    .build()
            keyGenerator.init(spec)
            return keyGenerator.generateKey()
        }

        private companion object {
            const val ANDROID_KEYSTORE = "AndroidKeyStore"
            const val KEY_ALIAS = "mythos_library_aes256_v1"
            const val KEY_SIZE_BITS = 256
        }
    }
