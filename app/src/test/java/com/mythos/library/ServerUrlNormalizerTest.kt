package com.mythos.library

import com.mythos.library.core.crypto.SecureAuthStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerUrlNormalizerTest {

    @Test
    fun addsHttpsWhenSchemeOmittedForRemoteHost() {
        assertEquals(
            "https://my-mythos.onrender.com",
            SecureAuthStore.normalizeServerUrl("  my-mythos.onrender.com/  "),
        )
    }

    @Test
    fun addsHttpForLocalDevelopmentHosts() {
        assertEquals(
            "http://10.0.2.2:8080",
            SecureAuthStore.normalizeServerUrl("10.0.2.2:8080/"),
        )
        assertEquals(
            "http://localhost:8080",
            SecureAuthStore.normalizeServerUrl("localhost:8080"),
        )
    }

    @Test
    fun preservesExplicitSchemePortAndSubpath() {
        assertEquals(
            "https://books.example.com:8443/mythos",
            SecureAuthStore.normalizeServerUrl("https://books.example.com:8443/mythos///"),
        )
    }

    @Test
    fun rejectsUnsafeOrMalformedInputs() {
        assertNull(SecureAuthStore.normalizeServerUrl(""))
        assertNull(SecureAuthStore.normalizeServerUrl("   "))
        assertNull(SecureAuthStore.normalizeServerUrl("ftp://books.example.com"))
        assertNull(SecureAuthStore.normalizeServerUrl("https://user:pass@books.example.com"))
        assertNull(SecureAuthStore.normalizeServerUrl("https://books example.com"))
    }

    @Test
    fun enforcesCleartextPolicyAlignedWithNetworkSecurityConfig() {
        // Release policy (allowCleartext = false): reject all http:// URLs, including localhost.
        assertNull(SecureAuthStore.normalizeServerUrl("http://books.example.com", allowCleartext = false))
        assertNull(SecureAuthStore.normalizeServerUrl("http://localhost:8080", allowCleartext = false))
        assertNull(SecureAuthStore.normalizeServerUrl("http://10.0.2.2:8080", allowCleartext = false))
        assertEquals(
            "https://localhost:8080",
            SecureAuthStore.normalizeServerUrl("localhost:8080", allowCleartext = false),
        )

        // Debug policy (allowCleartext = true): only loopback/emulator hosts allow cleartext.
        assertNull(SecureAuthStore.normalizeServerUrl("http://books.example.com", allowCleartext = true))
        assertEquals(
            "https://localhost.evil.com",
            SecureAuthStore.normalizeServerUrl("localhost.evil.com", allowCleartext = true),
        )
        assertEquals(
            "http://127.0.0.1:8080",
            SecureAuthStore.normalizeServerUrl("http://127.0.0.1:8080/", allowCleartext = true),
        )
    }
}
