package com.mythos.library

import app.cash.turbine.test
import com.mythos.library.core.network.MythosApiInterceptor
import com.mythos.library.core.network.ServerStatusTracker
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ApiClientInterceptorTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun rewritesHostInjectsBearerAndRetriesColdStart503() {
        server.enqueue(MockResponse().setResponseCode(503).setBody("waking up"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))

        val tracker = ServerStatusTracker()
        val client = OkHttpClient.Builder()
            .addInterceptor(
                MythosApiInterceptor(
                    serverUrlProvider = { server.url("/").toString().trimEnd('/') },
                    bearerTokenProvider = { "mythos_m1_testtoken1234567890" },
                    userAgent = "MythosAndroid/1.0.0 (Android 35; Test)",
                    statusTracker = tracker,
                ),
            )
            .build()

        val req = Request.Builder()
            .url("${MythosApiInterceptor.PLACEHOLDER_BASE_URL}api/v1/auth/me")
            .get()
            .build()

        val resp = client.newCall(req).execute()
        assertEquals(200, resp.code)
        resp.close()

        val firstRecorded = server.takeRequest()
        assertEquals("/api/v1/auth/me", firstRecorded.path)
        assertEquals("Bearer mythos_m1_testtoken1234567890", firstRecorded.getHeader("Authorization"))
        assertTrue(firstRecorded.getHeader("User-Agent")!!.startsWith("MythosAndroid/"))
    }

    @Test
    fun omitsBearerHeaderOnHealthCheckAndEmitsSessionRevokedOn401() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok"}"""))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"revoked"}"""))

        val tracker = ServerStatusTracker()
        val client = OkHttpClient.Builder()
            .addInterceptor(
                MythosApiInterceptor(
                    serverUrlProvider = { server.url("/").toString().trimEnd('/') },
                    bearerTokenProvider = { "mythos_m1_testtoken1234567890" },
                    userAgent = "MythosAndroid/1.0.0",
                    statusTracker = tracker,
                ),
            )
            .build()

        val healthReq = Request.Builder()
            .url(server.url("/health"))
            .get()
            .build()
        client.newCall(healthReq).execute().close()
        val recordedHealth = server.takeRequest()
        assertNull(recordedHealth.getHeader("Authorization"))

        tracker.sessionRevoked.test {
            val meReq = Request.Builder()
                .url("${MythosApiInterceptor.PLACEHOLDER_BASE_URL}api/v1/auth/me")
                .get()
                .build()
            val resp401 = client.newCall(meReq).execute()
            assertEquals(401, resp401.code)
            resp401.close()

            assertEquals(Unit, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }
}
