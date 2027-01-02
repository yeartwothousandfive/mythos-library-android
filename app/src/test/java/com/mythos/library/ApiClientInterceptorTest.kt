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
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import com.mythos.library.core.network.RetryDelay
import com.mythos.library.core.network.ThreadRetryDelay
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

class ApiClientInterceptorTest {

    /** Records requested backoff durations instead of sleeping; [onSleep] decides the outcome. */
    private class RecordingRetryDelay(
        private val onSleep: (okhttp3.Call, Long) -> Boolean = { _, _ -> true },
    ) : RetryDelay {
        val requestedDelaysMs = mutableListOf<Long>()

        override fun sleep(call: okhttp3.Call, durationMs: Long): Boolean {
            requestedDelaysMs += durationMs
            return onSleep(call, durationMs)
        }
    }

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

    @Test
    fun doesNotRetryOrLogErrorWhenGetCallIsCanceled() {
        val logged = mutableListOf<Triple<LogLevel, String, String>>()
        val retryDelay = RecordingRetryDelay()
        val client = clientWith(retryDelay, logCallback = { level, tag, msg -> logged.add(Triple(level, tag, msg)) })

        val call = client.newCall(placeholderGet("api/v1/books/240001/cover"))
        call.cancel()

        try {
            call.execute()
            fail("Expected canceled call to throw IOException")
        } catch (_: IOException) {
            // Expected
        }

        assertTrue("Canceled call must never request a retry backoff", retryDelay.requestedDelaysMs.isEmpty())
        assertEquals(0, server.requestCount)
        assertTrue(
            "Canceled call must not emit WARN/ERROR logs: $logged",
            logged.none { it.first == LogLevel.WARN || it.first == LogLevel.ERROR },
        )
    }

    @Test
    fun abortsRetryBackoffWhenCallCanceledDuringColdStartRetry() {
        server.enqueue(MockResponse().setResponseCode(503).setBody("waking up"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))

        // Simulates the user canceling while the interceptor waits for the backoff.
        val retryDelay = RecordingRetryDelay { call, _ ->
            call.cancel()
            false
        }
        val client = clientWith(retryDelay)

        try {
            client.newCall(placeholderGet("api/v1/books/1/cover")).execute()
            fail("Expected canceled retry call to throw IOException")
        } catch (_: IOException) {
            // Expected
        }

        assertEquals(listOf(TEST_BACKOFF_MS), retryDelay.requestedDelaysMs)
        assertEquals("The second attempt must never be sent", 1, server.requestCount)
    }

    @Test
    fun retriesColdStartGetWithLinearBackoffThenReturnsFinalResponse() {
        server.enqueue(MockResponse().setResponseCode(502))
        server.enqueue(MockResponse().setResponseCode(504))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))
        val retryDelay = RecordingRetryDelay()

        clientWith(retryDelay).newCall(placeholderGet("api/v1/sync")).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        assertEquals(listOf(TEST_BACKOFF_MS, 2 * TEST_BACKOFF_MS), retryDelay.requestedDelaysMs)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun stopsRetryingAfterMaxAttemptsAndReturnsLastColdStartResponse() {
        repeat(4) { server.enqueue(MockResponse().setResponseCode(503)) }
        val retryDelay = RecordingRetryDelay()

        clientWith(retryDelay).newCall(placeholderGet("api/v1/sync")).execute().use { resp ->
            assertEquals(503, resp.code)
        }

        assertEquals(2, retryDelay.requestedDelaysMs.size)
        assertEquals("1 initial attempt + 2 retries", 3, server.requestCount)
    }

    @Test
    fun neverRetriesNonIdempotentPost() {
        server.enqueue(MockResponse().setResponseCode(503))
        val retryDelay = RecordingRetryDelay()
        val post = Request.Builder()
            .url("${MythosApiInterceptor.PLACEHOLDER_BASE_URL}api/v1/mutations")
            .post("{}".toRequestBody("application/json".toMediaType()))
            .build()

        clientWith(retryDelay).newCall(post).execute().use { resp ->
            assertEquals(503, resp.code)
        }

        assertTrue(retryDelay.requestedDelaysMs.isEmpty())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun threadRetryDelayReturnsFalseImmediatelyForCanceledCall() {
        val call = OkHttpClient().newCall(Request.Builder().url(server.url("/")).build())
        call.cancel()

        assertFalse(ThreadRetryDelay.sleep(call, durationMs = 60_000L))
    }

    private fun clientWith(
        retryDelay: RetryDelay,
        logCallback: ((LogLevel, String, String) -> Unit)? = null,
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(
            MythosApiInterceptor(
                serverUrlProvider = { server.url("/").toString().trimEnd('/') },
                bearerTokenProvider = { "mythos_m1_testtoken1234567890" },
                userAgent = "MythosAndroid/1.0.0",
                statusTracker = ServerStatusTracker(),
                logCallback = logCallback,
                retryBackoffMs = TEST_BACKOFF_MS,
                retryDelay = retryDelay,
            ),
        )
        .build()

    private fun placeholderGet(path: String): Request = Request.Builder()
        .url("${MythosApiInterceptor.PLACEHOLDER_BASE_URL}$path")
        .get()
        .build()

    @Test
    fun omitsBearerAndDoesNotRevokeSessionForCrossOriginHost() =
        runTest {
            val foreignServer = MockWebServer()
            foreignServer.start()
            try {
                foreignServer.enqueue(MockResponse().setResponseCode(401).setBody("unauthorized"))
                server.enqueue(MockResponse().setResponseCode(200).setBody("image-bytes"))

                val tracker = ServerStatusTracker()
                val imageClient =
                    OkHttpClient
                        .Builder()
                        .addInterceptor(
                            MythosApiInterceptor(
                                serverUrlProvider = { server.url("/").toString().trimEnd('/') },
                                bearerTokenProvider = { "mythos_m1_secret_token" },
                                userAgent = "MythosAndroid/1.0.0",
                                statusTracker = tracker,
                                defaultAcceptHeader = null,
                            ),
                        ).build()

                tracker.sessionRevoked.test {
                    // Cross-origin absolute request must never carry Bearer or revoke Mythos session on 401.
                    val foreignReq =
                        Request
                            .Builder()
                            .url(foreignServer.url("/cover.jpg"))
                            .get()
                            .build()
                    imageClient.newCall(foreignReq).execute().use { resp ->
                        assertEquals(401, resp.code)
                    }
                    val foreignRecorded = foreignServer.takeRequest()
                    assertNull(
                        "Cross-origin host must not receive Authorization",
                        foreignRecorded.getHeader("Authorization"),
                    )
                    assertNull("Image client must omit Accept: application/json", foreignRecorded.getHeader("Accept"))
                    expectNoEvents()

                    // Same-origin absolute request still receives Bearer, without Accept: application/json.
                    val sameOriginReq =
                        Request
                            .Builder()
                            .url(server.url("/api/v1/books/1/cover"))
                            .get()
                            .build()
                    imageClient.newCall(sameOriginReq).execute().use { resp ->
                        assertEquals(200, resp.code)
                    }
                    val sameRecorded = server.takeRequest()
                    assertEquals("Bearer mythos_m1_secret_token", sameRecorded.getHeader("Authorization"))
                    assertNull(sameRecorded.getHeader("Accept"))
                    cancelAndIgnoreRemainingEvents()
                }
            } finally {
                foreignServer.shutdown()
            }
        }

    @Test
    fun transferClientSelectorRoutesCrossHostUrlsToStorageClient() {
        val apiClient = OkHttpClient.Builder().build()
        val storageClient = OkHttpClient.Builder().build()
        val configured = "https://books.example.com"

        assertEquals(
            apiClient,
            com.mythos.library.core.transfer.TransferManager.selectTransferClient(
                resolvedUrl = "${MythosApiInterceptor.PLACEHOLDER_BASE_URL}api/v1/books/1/file",
                requiresAuth = true,
                configuredServerUrl = configured,
                apiClient = apiClient,
                storageClient = storageClient,
            ),
        )
        assertEquals(
            apiClient,
            com.mythos.library.core.transfer.TransferManager.selectTransferClient(
                resolvedUrl = "https://books.example.com/api/v1/books/1/file",
                requiresAuth = true,
                configuredServerUrl = configured,
                apiClient = apiClient,
                storageClient = storageClient,
            ),
        )
        assertEquals(
            storageClient,
            com.mythos.library.core.transfer.TransferManager.selectTransferClient(
                resolvedUrl = "https://r2.cloudflarestorage.com/bucket/file.epub",
                requiresAuth = true,
                configuredServerUrl = configured,
                apiClient = apiClient,
                storageClient = storageClient,
            ),
        )
        assertEquals(
            storageClient,
            com.mythos.library.core.transfer.TransferManager.selectTransferClient(
                resolvedUrl = "https://books.example.com/api/v1/books/1/file",
                requiresAuth = false,
                configuredServerUrl = configured,
                apiClient = apiClient,
                storageClient = storageClient,
            ),
        )
    }

    private companion object {
        const val TEST_BACKOFF_MS = 1_000L
    }
}
