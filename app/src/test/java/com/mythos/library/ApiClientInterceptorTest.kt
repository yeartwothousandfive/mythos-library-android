package com.mythos.library

import app.cash.turbine.test
import com.mythos.library.core.logging.LogLevel
import com.mythos.library.core.network.MythosApiInterceptor
import com.mythos.library.core.network.ServerStatusTracker
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun logsSanitizedQueryAndRedactedErrorBodySnippetOnHttpError() {
        server.enqueue(
            MockResponse()
                .setResponseCode(500)
                .setBody("""{"error":"db timeout","token":"secret_value_123"}"""),
        )

        val logged = mutableListOf<Triple<LogLevel, String, String>>()
        val client = OkHttpClient.Builder()
            .addInterceptor(
                MythosApiInterceptor(
                    serverUrlProvider = { server.url("/").toString().trimEnd('/') },
                    bearerTokenProvider = { "mythos_m1_testtoken1234567890" },
                    userAgent = "MythosAndroid/1.0.0",
                    statusTracker = ServerStatusTracker(),
                    logCallback = { level, tag, msg -> logged.add(Triple(level, tag, msg)) },
                ),
            )
            .build()

        val req = Request.Builder()
            .url("${MythosApiInterceptor.PLACEHOLDER_BASE_URL}api/v1/sync?since=2026-12-19&token=leakme")
            .get()
            .build()
        val resp = client.newCall(req).execute()
        assertEquals(500, resp.code)
        resp.close()

        val httpLog = logged.first { it.second == "HTTP" }
        assertEquals(LogLevel.ERROR, httpLog.first)
        assertTrue(httpLog.third.contains("since=2026-12-19"))
        assertFalse(httpLog.third.contains("leakme"))
        assertFalse(httpLog.third.contains("secret_value_123"))
        assertTrue(httpLog.third.contains("db timeout"))
        assertTrue(httpLog.third.contains("[REDACTED]"))
    }
}
