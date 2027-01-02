package com.mythos.library.core.network

import android.os.Build
import com.mythos.library.BuildConfig
import com.mythos.library.core.crypto.SecureAuthStore
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.logging.LogLevel
import com.mythos.library.core.logging.LogRedactor
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApiClient

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class StorageClient

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ImageClient

/**
 * Tracks slow requests (e.g. Render Free cold starts lasting 15–45s) and emits
 * global session-revoked signals on HTTP 401 responses.
 */
@Singleton
class ServerStatusTracker
    @Inject
    constructor() {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val activeRequests = AtomicInteger(0)

        @Volatile
        private var slowBannerJob: Job? = null

        private val _isWakingServer = MutableStateFlow(false)
        val isWakingServer: StateFlow<Boolean> = _isWakingServer.asStateFlow()

        private val _sessionRevoked = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val sessionRevoked: SharedFlow<Unit> = _sessionRevoked.asSharedFlow()

        fun onRequestStarted() {
            if (activeRequests.incrementAndGet() == 1) {
                slowBannerJob?.cancel()
                slowBannerJob =
                    scope.launch {
                        delay(COLD_START_HINT_DELAY_MS)
                        if (activeRequests.get() > 0) {
                            _isWakingServer.value = true
                        }
                    }
            }
        }

        fun onRequestFinished() {
            if (activeRequests.decrementAndGet() <= 0) {
                activeRequests.set(0)
                slowBannerJob?.cancel()
                _isWakingServer.value = false
            }
        }

        fun notifySessionRevoked() {
            _sessionRevoked.tryEmit(Unit)
        }

        private companion object {
            const val COLD_START_HINT_DELAY_MS = 3_000L
        }
    }

/**
 * Waits between cold-start retries. Injected so tests can assert retry decisions without
 * sleeping on the wall clock.
 */
fun interface RetryDelay {
    /** Returns true to proceed with the retry, false when the call was canceled meanwhile. */
    fun sleep(
        call: Call,
        durationMs: Long,
    ): Boolean
}

internal object ThreadRetryDelay : RetryDelay {
    override fun sleep(
        call: Call,
        durationMs: Long,
    ): Boolean {
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(durationMs)
        while (true) {
            if (call.isCanceled()) return false
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
            if (remainingMs <= 0L) return !call.isCanceled()
            try {
                Thread.sleep(minOf(remainingMs, CANCEL_POLL_INTERVAL_MS))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
    }
}

private const val CANCEL_POLL_INTERVAL_MS = 50L

/**
 * Dynamic host rewrite, origin-scoped Bearer injection, BotGuard-compliant User-Agent, and
 * Render Free cold-start retry (idempotent GET requests on 502/503/504).
 */
class MythosApiInterceptor(
    private val serverUrlProvider: () -> String,
    private val bearerTokenProvider: () -> String,
    private val userAgent: String,
    private val statusTracker: ServerStatusTracker,
    private val logCallback: ((LogLevel, String, String) -> Unit)? = null,
    private val retryBackoffMs: Long = RETRY_BACKOFF_MS,
    private val retryDelay: RetryDelay = ThreadRetryDelay,
    private val defaultAcceptHeader: String? = "application/json",
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val isAbsoluteOverride = original.url.host != PLACEHOLDER_HOST
        val configuredBase = serverUrlProvider().toHttpUrlOrNull()
        val targetUrl =
            if (isAbsoluteOverride) {
                original.url
            } else {
                val base =
                    configuredBase
                        ?: throw IOException("Mythos server URL is not configured.")
                val basePath = base.encodedPath.trimEnd('/')
                val combinedPath =
                    if (basePath.isEmpty() || basePath == "/") {
                        original.url.encodedPath
                    } else {
                        "$basePath${original.url.encodedPath}"
                    }
                original.url
                    .newBuilder()
                    .scheme(base.scheme)
                    .host(base.host)
                    .port(base.port)
                    .encodedPath(combinedPath)
                    .build()
            }

        val isConfiguredOrigin = !isAbsoluteOverride || isSameOrigin(targetUrl, configuredBase)

        val reqBuilder =
            original
                .newBuilder()
                .url(targetUrl)
                .header("User-Agent", userAgent)
        if (defaultAcceptHeader != null && original.header("Accept") == null) {
            reqBuilder.header("Accept", defaultAcceptHeader)
        }

        val token = bearerTokenProvider()
        val isLoginOrHealth =
            targetUrl.encodedPath.endsWith("/api/v1/auth/login") ||
                targetUrl.encodedPath.endsWith("/health")
        if (!isConfiguredOrigin) {
            reqBuilder.removeHeader("Authorization")
        } else if (token.isNotBlank() && !isLoginOrHealth && original.header("Authorization") == null) {
            reqBuilder.header("Authorization", "Bearer $token")
        }

        val request = reqBuilder.build()
        val isIdempotentGet = request.method.equals("GET", ignoreCase = true)
        val rawPathWithQuery =
            buildString {
                append(targetUrl.encodedPath)
                targetUrl.encodedQuery?.takeIf { it.isNotBlank() }?.let { q ->
                    append('?')
                    append(q)
                }
            }
        val displayTarget = "${request.method} ${LogRedactor.sanitizeUrl(rawPathWithQuery)}"
        val isCoverFetch = targetUrl.encodedPath.contains("/cover", ignoreCase = true)
        val startedAtMs = System.currentTimeMillis()

        statusTracker.onRequestStarted()
        try {
            var attempt = 0
            while (true) {
                attempt++
                val response =
                    try {
                        chain.proceed(request)
                    } catch (ioe: IOException) {
                        if (chain.call().isCanceled()) {
                            throw ioe
                        }
                        if (isIdempotentGet && attempt <= MAX_COLD_START_RETRIES) {
                            logCallback?.invoke(
                                LogLevel.WARN,
                                "HTTP",
                                "$displayTarget error (${ioe.javaClass.simpleName}: ${ioe.message}); retry $attempt/$MAX_COLD_START_RETRIES",
                            )
                            if (!sleepForRetry(chain.call(), attempt * retryBackoffMs)) {
                                throw IOException("Canceled", ioe)
                            }
                            continue
                        }
                        val elapsedMs = System.currentTimeMillis() - startedAtMs
                        logCallback?.invoke(
                            LogLevel.ERROR,
                            "HTTP",
                            "$displayTarget failed after ${elapsedMs}ms (${ioe.javaClass.simpleName}: ${ioe.message})",
                        )
                        throw ioe
                    }

                if (response.code == 401 && isConfiguredOrigin && !isLoginOrHealth && token.isNotBlank()) {
                    logCallback?.invoke(LogLevel.WARN, "Auth", "HTTP 401 on $displayTarget — session revoked")
                    statusTracker.notifySessionRevoked()
                }

                if (isIdempotentGet && response.code in RETRYABLE_CODES && attempt <= MAX_COLD_START_RETRIES) {
                    if (chain.call().isCanceled()) {
                        response.close()
                        throw IOException("Canceled")
                    }
                    logCallback?.invoke(
                        LogLevel.WARN,
                        "HTTP",
                        "$displayTarget -> HTTP ${response.code}; cold-start retry $attempt/$MAX_COLD_START_RETRIES",
                    )
                    response.close()
                    if (!sleepForRetry(chain.call(), attempt * retryBackoffMs)) {
                        throw IOException("Canceled")
                    }
                    continue
                }

                val elapsedMs = System.currentTimeMillis() - startedAtMs
                val responseLevel =
                    when {
                        response.code >= 500 -> LogLevel.ERROR
                        response.code >= 400 -> LogLevel.WARN
                        isCoverFetch -> LogLevel.DEBUG
                        else -> LogLevel.INFO
                    }
                logCallback?.invoke(
                    responseLevel,
                    "HTTP",
                    formatHttpResponseLog(displayTarget, response, elapsedMs, includeErrorBody = response.code >= 400),
                )
                return response
            }
        } finally {
            statusTracker.onRequestFinished()
        }
    }

    private fun sleepForRetry(
        call: Call,
        durationMs: Long,
    ): Boolean {
        if (call.isCanceled()) return false
        if (durationMs <= 0L) return true
        return retryDelay.sleep(call, durationMs)
    }

    companion object {
        const val PLACEHOLDER_HOST = "mythos.invalid"
        const val PLACEHOLDER_BASE_URL = "https://$PLACEHOLDER_HOST/"
        private const val MAX_COLD_START_RETRIES = 2
        private const val RETRY_BACKOFF_MS = 2_000L
        private val RETRYABLE_CODES = setOf(502, 503, 504)
        private val WHITESPACE_REGEX = Regex("\\s+")

        /**
         * Returns true iff [target] shares the exact `(scheme, host, port)` origin of [configured].
         * OkHttp normalizes default ports (80/443) and host casing.
         */
        internal fun isSameOrigin(
            target: HttpUrl?,
            configured: HttpUrl?,
        ): Boolean {
            if (target == null || configured == null) return false
            return target.scheme.equals(configured.scheme, ignoreCase = true) &&
                target.host.equals(configured.host, ignoreCase = true) &&
                target.port == configured.port
        }

        internal fun formatHttpResponseLog(
            target: String,
            response: Response,
            elapsedMs: Long,
            includeErrorBody: Boolean,
        ): String {
            val contentLength = response.body?.contentLength() ?: -1L
            val sizePart = if (contentLength >= 0L) ", ${contentLength}B" else ""
            val errorSnippet =
                if (includeErrorBody) {
                    runCatching {
                        response
                            .peekBody(512L)
                            .string()
                            .replace(WHITESPACE_REGEX, " ")
                            .trim()
                            .take(300)
                    }.getOrNull()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { " body=${LogRedactor.redact(it)}" }
                        .orEmpty()
                } else {
                    ""
                }
            return "$target -> HTTP ${response.code} (${elapsedMs}ms$sizePart)$errorSnippet"
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    private val userAgent: String by lazy {
        val model = Build.MODEL?.replace(Regex("[^A-Za-z0-9._ -]"), "") ?: "Android"
        "MythosAndroid/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.SDK_INT}; $model)"
    }

    @Provides
    @Singleton
    fun provideJson(): Json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
            explicitNulls = false
            encodeDefaults = true
            coerceInputValues = true
        }

    @Provides
    @Singleton
    @ApiClient
    fun provideApiOkHttpClient(
        authStore: SecureAuthStore,
        statusTracker: ServerStatusTracker,
        appLogger: AppLogger,
    ): OkHttpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .addInterceptor(
                MythosApiInterceptor(
                    serverUrlProvider = { authStore.snapshotServerUrl() },
                    bearerTokenProvider = { authStore.snapshotBearerToken() },
                    userAgent = userAgent,
                    statusTracker = statusTracker,
                    logCallback = { level, tag, message -> appLogger.log(level, tag, message) },
                ),
            ).build()

    /**
     * Shares [apiClient]'s connection pool and dispatcher for Coil cover image requests,
     * omitting `Accept: application/json` while preserving origin-scoped Bearer auth.
     */
    @Provides
    @Singleton
    @ImageClient
    fun provideImageOkHttpClient(
        @ApiClient apiClient: OkHttpClient,
        authStore: SecureAuthStore,
        statusTracker: ServerStatusTracker,
        appLogger: AppLogger,
    ): OkHttpClient =
        apiClient
            .newBuilder()
            .apply { interceptors().clear() }
            .addInterceptor(
                MythosApiInterceptor(
                    serverUrlProvider = { authStore.snapshotServerUrl() },
                    bearerTokenProvider = { authStore.snapshotBearerToken() },
                    userAgent = userAgent,
                    statusTracker = statusTracker,
                    logCallback = { level, tag, message -> appLogger.log(level, tag, message) },
                    defaultAcceptHeader = null,
                ),
            ).build()

    /**
     * Separate OkHttp client for direct Cloudflare R2 presigned GET/PUT transfers:
     * MUST NEVER attach the Mythos Bearer Authorization header (R2 returns HTTP 400).
     */
    @Provides
    @Singleton
    @StorageClient
    fun provideStorageOkHttpClient(appLogger: AppLogger): OkHttpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(300, TimeUnit.SECONDS)
            .writeTimeout(300, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val request =
                    chain
                        .request()
                        .newBuilder()
                        .removeHeader("Authorization")
                        .header("User-Agent", userAgent)
                        .build()
                val target = "${request.method} ${request.url.host}${request.url.encodedPath}"
                val startedAtMs = System.currentTimeMillis()
                try {
                    val response = chain.proceed(request)
                    val elapsedMs = System.currentTimeMillis() - startedAtMs
                    val level = if (response.isSuccessful) LogLevel.INFO else LogLevel.ERROR
                    appLogger.log(
                        level,
                        "Storage",
                        MythosApiInterceptor.formatHttpResponseLog(
                            target,
                            response,
                            elapsedMs,
                            includeErrorBody = !response.isSuccessful,
                        ),
                    )
                    response
                } catch (ioe: IOException) {
                    if (!chain.call().isCanceled()) {
                        val elapsedMs = System.currentTimeMillis() - startedAtMs
                        appLogger.e(
                            "Storage",
                            "$target failed after ${elapsedMs}ms (${ioe.javaClass.simpleName}: ${ioe.message})",
                        )
                    }
                    throw ioe
                }
            }.build()

    @Provides
    @Singleton
    fun provideRetrofit(
        @ApiClient apiClient: OkHttpClient,
        json: Json,
    ): Retrofit =
        Retrofit
            .Builder()
            .baseUrl(MythosApiInterceptor.PLACEHOLDER_BASE_URL)
            .client(apiClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()

    @Provides
    @Singleton
    fun provideMythosApiService(retrofit: Retrofit): MythosApiService = retrofit.create(MythosApiService::class.java)
}
