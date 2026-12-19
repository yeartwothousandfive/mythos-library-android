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
}
