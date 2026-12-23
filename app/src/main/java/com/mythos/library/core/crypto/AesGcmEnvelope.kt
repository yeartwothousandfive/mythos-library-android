package com.mythos.library.core.crypto

import java.security.GeneralSecurityException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts/decrypts the strings persisted by [SecureAuthStore].
 *
 * [KeystoreCrypto] is the production implementation backed by AndroidKeyStore;
 * tests substitute a fake.
 */
interface StringCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(encoded: String): String?
}

/**
 * Self-describing AES-GCM envelope: `[1-byte IV length][IV][ciphertext + tag]`, Base64 (NO_WRAP).
 *
 * Kept free of AndroidKeyStore so the format can be exercised with any AES-256 [SecretKey]
 * on the JVM; [KeystoreCrypto] supplies the hardware-backed key.
 */
internal object AesGcmEnvelope {
    const val IV_LENGTH_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val MIN_CIPHERTEXT_BYTES = 16 // AES-GCM authentication tag

    fun encrypt(plaintext: String, key: SecretKey): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + ciphertext.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
        return Base64.getEncoder().encodeToString(combined)
    }

    /**
     * @throws IllegalArgumentException for malformed envelopes
     * @throws GeneralSecurityException when the payload was tampered with or the key is wrong
     */
    fun decrypt(encoded: String, key: SecretKey): String {
        val combined = Base64.getDecoder().decode(encoded)
        require(combined.size >= 1 + IV_LENGTH_BYTES + MIN_CIPHERTEXT_BYTES) { "Envelope too short" }
        val ivLength = combined[0].toInt() and 0xFF
        require(ivLength == IV_LENGTH_BYTES) { "Unsupported IV length $ivLength" }
        val iv = combined.copyOfRange(1, 1 + ivLength)
        val ciphertext = combined.copyOfRange(1 + ivLength, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }
}
