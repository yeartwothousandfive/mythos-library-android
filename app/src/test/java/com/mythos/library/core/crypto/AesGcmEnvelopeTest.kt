package com.mythos.library.core.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class AesGcmEnvelopeTest {

    private val key: SecretKey = newAesKey()

    private fun newAesKey(): SecretKey =
        KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun roundTripsPlainAndUnicodeText() {
        val samples = listOf(
            "",
            "mythos_m1_testtoken1234567890",
            "https://books.example.com/mythos",
            "ünïcode ✓ 日本語 🔐",
            "line1\nline2\t\"quoted\"",
        )
        for (plaintext in samples) {
            val envelope = AesGcmEnvelope.encrypt(plaintext, key)
            assertEquals(plaintext, AesGcmEnvelope.decrypt(envelope, key))
        }
    }

    @Test
    fun usesAFreshRandomIvForEveryEncryption() {
        val first = AesGcmEnvelope.encrypt("same plaintext", key)
        val second = AesGcmEnvelope.encrypt("same plaintext", key)

        assertNotEquals(first, second)
        val firstIv = ivOf(first)
        val secondIv = ivOf(second)
        assertEquals(AesGcmEnvelope.IV_LENGTH_BYTES, firstIv.size)
        assertTrue("IV must not repeat across encryptions", !firstIv.contentEquals(secondIv))
    }

    @Test
    fun rejectsTamperedCiphertext() {
        val envelope = AesGcmEnvelope.encrypt("secret", key)
        val bytes = Base64.getDecoder().decode(envelope)
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0x01).toByte()
        val tampered = Base64.getEncoder().encodeToString(bytes)

        assertThrows(GeneralSecurityException::class.java) {
            AesGcmEnvelope.decrypt(tampered, key)
        }
    }

    @Test
    fun rejectsEnvelopeEncryptedWithADifferentKey() {
        val envelope = AesGcmEnvelope.encrypt("secret", newAesKey())

        assertThrows(GeneralSecurityException::class.java) {
            AesGcmEnvelope.decrypt(envelope, key)
        }
    }

    @Test
    fun rejectsTruncatedOrMalformedEnvelopes() {
        assertThrows(IllegalArgumentException::class.java) {
            AesGcmEnvelope.decrypt("not-base64!!", key)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AesGcmEnvelope.decrypt(Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3)), key)
        }

        val wrongIvLength = AesGcmEnvelope.encrypt("secret", key).let { envelope ->
            val bytes = Base64.getDecoder().decode(envelope)
            bytes[0] = 8
            Base64.getEncoder().encodeToString(bytes)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AesGcmEnvelope.decrypt(wrongIvLength, key)
        }
    }

    private fun ivOf(envelope: String): ByteArray {
        val bytes = Base64.getDecoder().decode(envelope)
        val ivLength = bytes[0].toInt() and 0xFF
        return bytes.copyOfRange(1, 1 + ivLength)
    }
}
