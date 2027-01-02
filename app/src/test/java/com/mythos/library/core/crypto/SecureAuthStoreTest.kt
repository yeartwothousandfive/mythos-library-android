package com.mythos.library.core.crypto

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.testing.FakeStringCipher
import com.mythos.library.testing.testDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class SecureAuthStoreTest {

    private lateinit var context: Context
    private lateinit var scope: CoroutineScope
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var cipher: FakeStringCipher
    private lateinit var store: SecureAuthStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        dataStore = testDataStore(context, scope)
        cipher = FakeStringCipher()
        store = newStore()
    }

    @After
    fun tearDown() {
        runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
    }

    private fun newStore(): SecureAuthStore =
        SecureAuthStore(dataStore, cipher, AppLogger(context))

    @Test
    fun savesCredentialsAndDecryptsThemOnAFreshInstance() = runBlocking {
        store.saveCredentials(
            serverUrl = "https://books.example.com/mythos/",
            bearerToken = "mythos_m1_token",
            tokenId = 7L,
            deviceName = "Pixel",
            expiresAt = "2027-01-01 00:00:00",
        )

        val saved = newStore().currentSession()
        assertEquals("https://books.example.com/mythos", saved.serverUrl)
        assertEquals("mythos_m1_token", saved.bearerToken)
        assertEquals(7L, saved.tokenId)
        assertEquals("Pixel", saved.deviceName)
        assertTrue(saved.isAuthenticated)
        assertEquals("https://books.example.com/mythos", store.snapshotServerUrl())
        assertEquals("mythos_m1_token", store.snapshotBearerToken())
    }

    @Test
    fun persistsLastSyncDynamicColorAndNormalizedServerUrl() = runBlocking {
        store.saveServerUrl("other.example.com")
        store.updateLastSyncUtc("2026-12-23 21:00:00")
        store.setDynamicColorEnabled(true)

        val session = newStore().currentSession()
        assertEquals("https://other.example.com", session.serverUrl)
        assertEquals("2026-12-23 21:00:00", session.lastSyncUtc)
        assertTrue(session.dynamicColorEnabled)
    }

    @Test
    fun clearTokenOnlyKeepsServerUrlAndSyncCursor() = runBlocking {
        store.saveCredentials(
            serverUrl = "https://books.example.com",
            bearerToken = "mythos_m1_token",
            tokenId = 7L,
            deviceName = "Pixel",
            expiresAt = "2027-01-01 00:00:00",
        )
        store.updateLastSyncUtc("2026-12-23 21:00:00")

        store.clearTokenOnly()

        val cleared = newStore().currentSession()
        assertEquals("https://books.example.com", cleared.serverUrl)
        assertEquals("", cleared.bearerToken)
        assertFalse(cleared.isAuthenticated)
        assertEquals("2026-12-23 21:00:00", cleared.lastSyncUtc)
        assertEquals("", store.snapshotBearerToken())
    }

    @Test
    fun invalidatedKeyFailsClosedInsteadOfThrowing() = runBlocking {
        store.saveCredentials(
            serverUrl = "https://books.example.com",
            bearerToken = "mythos_m1_token",
            tokenId = 7L,
            deviceName = "Pixel",
            expiresAt = "2027-01-01 00:00:00",
        )

        cipher.failDecrypt = true
        val session = newStore().currentSession()

        assertEquals("", session.serverUrl)
        assertEquals("", session.bearerToken)
        assertFalse(session.isAuthenticated)
        assertEquals(7L, session.tokenId)
    }

    @Test
    fun rejectsNonHttpServerUrl() = runBlocking {
        var rejected = false
        try {
            store.saveServerUrl("ftp://not-http")
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue("Non-http(s) URL must be rejected", rejected)
        assertNull(SecureAuthStore.normalizeServerUrl("not a url"))
    }

    @Test
    fun transientDecryptFailureIsNotCachedPermanently() =
        runBlocking {
            store.saveCredentials(
                serverUrl = "https://books.example.com",
                bearerToken = "mythos_m1_token",
                tokenId = 7L,
                deviceName = "Pixel",
                expiresAt = "2027-01-01 00:00:00",
            )

            val freshStore = newStore()
            cipher.failDecrypt = true
            val failed = freshStore.currentSession()
            assertFalse(failed.isAuthenticated)

            // Once Keystore recovers, the same SecureAuthStore instance must retry and succeed.
            cipher.failDecrypt = false
            val recovered = freshStore.currentSession()
            assertTrue(recovered.isAuthenticated)
            assertEquals("https://books.example.com", recovered.serverUrl)
            assertEquals("mythos_m1_token", recovered.bearerToken)
        }

    @Test
    fun detectsServerSwitchEvenAfterSaveServerUrlUpdatesLoginInput() =
        runBlocking {
            store.saveCredentials(
                serverUrl = "https://server-a.example.com",
                bearerToken = "mythos_m1_a",
                tokenId = 1L,
                deviceName = "Pixel",
                expiresAt = "2027-01-01 00:00:00",
            )
            store.clearTokenOnly()
            store.saveServerUrl("https://server-b.example.com")

            assertFalse(store.isSwitchingServer("https://server-a.example.com"))
            assertTrue(store.isSwitchingServer("https://server-b.example.com"))
        }
}
